package com.example.boxexplorer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.box.sdkgen.client.BoxClient;
import com.box.sdkgen.managers.uploads.UploadFileVersionRequestBodyAttributesField;
import com.box.sdkgen.managers.uploads.UploadFileVersionRequestBody;
import com.box.sdkgen.managers.chunkeduploads.CreateFileUploadSessionForExistingFileRequestBody;
import com.box.sdkgen.managers.chunkeduploads.UploadFilePartHeaders;
import com.box.sdkgen.managers.chunkeduploads.CreateFileUploadSessionCommitRequestBody;
import com.box.sdkgen.managers.chunkeduploads.CreateFileUploadSessionCommitHeaders;
import com.box.sdkgen.schemas.uploadsession.UploadSession;
import com.box.sdkgen.schemas.uploadedpart.UploadedPart;
import com.box.sdkgen.schemas.uploadpart.UploadPart;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground Service (Dịch vụ chạy nổi có thông báo) chịu trách nhiệm tải tệp cục bộ đã biên tập lên Box.
 * Đảm bảo tiến trình tải lên không bị gián đoạn ngay cả khi người dùng thoát ứng dụng hoặc xoay màn hình.
 *
 * Chiến lược tải lên (Upload strategy):
 *  - Đối với tệp tin nhỏ ≤ CHUNKED_UPLOAD_THRESHOLD (20 MB): Tải lên nguyên khối bằng UploadsManager của SDK v10.
 *  - Đối với tệp tin lớn > CHUNKED_UPLOAD_THRESHOLD: Chia nhỏ tệp tin và tải lên song song/tuần tự thông qua ChunkedUploadsManager.
 */
public class BoxUploadService extends Service {

    /** Tag ghi log cho lớp BoxUploadService */
    private static final String TAG = "BoxUploadService";

    // ── Xử lý đa luồng (Concurrency) ──
    
    /** Hàng đợi xử lý tác vụ nền đơn luồng (đảm bảo các tệp tải lên tuần tự) */
    private ExecutorService executor;

    /** Handler liên kết trực tiếp với luồng chính UI để cập nhật giao diện */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // ── Kiểm soát tần suất cập nhật UI (Throttling) ──
    
    /** Thời gian mốc cuối cùng tiến trình tải được cập nhật lên UI */
    private long lastProgressUpdateTime = 0;

    /** Tỷ lệ phần trăm tiến trình tải cuối cùng được phát tín hiệu cập nhật */
    private int lastReportedPercent = -1;

    // ── Hệ thống Thông báo (Notification Components) ──
    
    /** Bộ quản lý thông báo hệ thống */
    private NotificationManager notificationManager;

    /** Đối tượng builder sinh nội dung thông báo nổi bật */
    private NotificationCompat.Builder notifBuilder;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Service lifecycle
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Override
    public void onCreate() {
        super.onCreate();
        // Khởi tạo luồng xử lý nền
        executor = Executors.newSingleThreadExecutor();
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        // Tạo kênh thông báo bắt buộc từ Android Oreo (API 26) trở lên
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        // Đọc các tham số được gửi kèm từ MainActivity
        String filePath = intent.getStringExtra(Constants.EXTRA_FILE_PATH);
        String boxFileId = intent.getStringExtra(Constants.EXTRA_BOX_FILE_ID);
        String boxFileName = intent.getStringExtra(Constants.EXTRA_BOX_FILE_NAME);

        if (filePath == null || boxFileId == null) {
            Log.e(TAG, "Thiếu các tham số bắt buộc để tiến hành tải lên, đang tắt dịch vụ.");
            stopSelf();
            return START_NOT_STICKY;
        }

        // Tạo và đưa dịch vụ lên trạng thái nổi bật (Foreground) bằng một thông báo hiển thị thanh tiến trình 0%
        // Yêu cầu này bắt buộc phải thực thi trong vòng 5 giây kể từ khi bắt đầu dịch vụ để tránh crash hệ thống
        Notification notification = buildProgressNotification(boxFileName != null ? boxFileName : "file", 0);
        startForeground(Constants.UPLOAD_NOTIFICATION_ID, notification);

        // Đẩy tác vụ tải tệp tin lên luồng nền Executor
        executor.execute(() -> {
            File localFile = new File(filePath);
            if (!localFile.exists()) {
                reportError("Tệp cục bộ cần tải lên không còn tồn tại: " + filePath);
                stopSelf(startId);
                return;
            }

            try {
                // Lựa chọn phương pháp tải lên tối ưu dựa trên kích thước tệp tin thực tế
                if (localFile.length() > Constants.CHUNKED_UPLOAD_THRESHOLD) {
                    performChunkedUpload(localFile, boxFileId, boxFileName);
                } else {
                    performSimpleUploadNewVersion(localFile, boxFileId, boxFileName);
                }
                reportComplete(); // Báo cáo tải lên thành công hoàn toàn
            } catch (Exception e) {
                Log.e(TAG, "Tiến trình tải lên thất bại", e);
                reportError(e.getMessage()); // Báo cáo lỗi
            } finally {
                // Rút dịch vụ khỏi chế độ chạy nổi bật và giải phóng thông báo
                stopForeground(true);
                // Dừng hẳn dịch vụ theo ID phiên làm việc hiện tại
                stopSelf(startId);
            }
        });

        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        // Không sử dụng cơ chế liên kết dịch vụ (Bound Service)
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        // Dọn dẹp luồng xử lý nền
        if (executor != null && !executor.isShutdown()) {
            executor.shutdown();
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Tải lên nguyên khối (Simple upload) — dành cho các tệp nhỏ ≤ 20 MB
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Tải lên một phiên bản mới của tệp tin bằng API UploadsManager của Box Java SDK v10.
     * Theo dõi tiến trình tải lên bằng cách bọc luồng đọc tệp qua bộ đếm luồng tùy biến CountingInputStream.
     *
     * @param localFile Tệp tin cục bộ cần tải lên.
     * @param boxFileId ID của tệp tin tương ứng trên đám mây Box.
     * @param fileName Tên của tệp tin hiển thị trên Box.
     * @throws Exception nếu xảy ra lỗi trong quá trình tải lên hoặc đóng/mở tệp.
     */
    private void performSimpleUploadNewVersion(File localFile, String boxFileId, String fileName) throws Exception {
        // Lấy BoxClient đã cấu hình
        BoxClient client = BoxClientManager.getInstance().getClient();
        long fileSize = localFile.length();

        // Mở luồng đọc tệp và bọc qua CountingInputStream để hứng sự kiện đọc byte
        try (FileInputStream fis = new FileInputStream(localFile);
             CountingInputStream cis = new CountingInputStream(fis, fileSize, percent -> {
                 // Nhận phần trăm byte đã đọc và cập nhật lên giao diện
                 throttledProgressUpdate(percent, fileName);
             })) {

            // Cấu hình thuộc tính metadata cho phiên bản tệp tải lên
            UploadFileVersionRequestBodyAttributesField attributes =
                    new UploadFileVersionRequestBodyAttributesField(fileName);

            // Đóng gói nội dung tệp tin cùng metadata vào cấu trúc Request Body của SDK v10
            UploadFileVersionRequestBody requestBody = new UploadFileVersionRequestBody.Builder(attributes, cis)
                    .fileFileName(fileName)
                    .build();

            // Tiến hành tải lên phiên bản mới lên Box thông qua SDK
            client.getUploads().uploadFileVersion(boxFileId, requestBody);
        }
        Log.i(TAG, "Đã hoàn thành tải lên tệp tin nguyên khối: " + fileName);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Tải lên phân đoạn (Chunked upload) — dành cho các tệp lớn > 20 MB
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Chia tệp lớn thành các phần nhỏ (mỗi phần mặc định 8MB) và tải lên thông qua ChunkedUploadsManager của Box SDK v10.
     *
     * Tiến trình thực hiện:
     *  1. Tạo phiên làm việc Chunked Upload mới -> Lấy mã Session ID và kích thước Chunk tối đa được Box chỉ định.
     *  2. Cắt tệp thành các phần byte tương ứng, tính mã băm SHA-1 cho mỗi mảnh byte đó.
     *  3. Tải lên từng mảnh nhỏ bằng SDK API, lưu trữ lại mảng thông tin xác nhận mảnh tải lên thành công.
     *  4. Hoàn tất (Commit) phiên làm việc bằng cách gửi toàn bộ thông tin mã băm các mảnh kèm chữ ký băm SHA-1 toàn vẹn của tệp tin.
     *
     * @param localFile Tệp tin cục bộ cần tải lên.
     * @param boxFileId ID của tệp tin tương ứng trên đám mây Box.
     * @param fileName Tên của tệp tin hiển thị trên Box.
     * @throws Exception nếu xảy ra lỗi mạng hoặc băm tính SHA-1.
     */
    private void performChunkedUpload(File localFile, String boxFileId, String fileName) throws Exception {
        BoxClient client = BoxClientManager.getInstance().getClient();
        long fileSize = localFile.length();

        // ── Bước 1: Tạo phiên làm việc Chunked Upload ──
        Log.i(TAG, "Khởi tạo phiên làm việc tải lên phân đoạn cho " + fileName + " (" + fileSize + " bytes)");

        CreateFileUploadSessionForExistingFileRequestBody requestBody =
                new CreateFileUploadSessionForExistingFileRequestBody(fileSize);

        // Gọi API sinh Session tải lên phân đoạn cho tệp tin đã tồn tại trên Box
        UploadSession session = client.getChunkedUploads()
                .createFileUploadSessionForExistingFile(boxFileId, requestBody);

        String sessionId = session.getId();
        int partSize = session.getPartSize().intValue(); // Kích thước phân đoạn được Box chỉ định (thường là 8MB)

        Log.i(TAG, "Phiên làm việc Chunked Upload được tạo thành công: ID=" + sessionId + ", kích thước phân đoạn=" + partSize);

        // ── Bước 2: Tải lên từng phân đoạn ──
        int totalParts = (int) Math.ceil((double) fileSize / partSize);
        List<UploadPart> uploadedParts = new ArrayList<>();
        MessageDigest fullDigest = MessageDigest.getInstance("SHA-1"); // Mã băm SHA-1 kiểm tra tính toàn vẹn của tệp gốc

        try (FileInputStream fis = new FileInputStream(localFile)) {
            for (int partIndex = 0; partIndex < totalParts; partIndex++) {
                long offset = (long) partIndex * partSize;
                int currentPartSize = (int) Math.min(partSize, fileSize - offset);

                // Đọc mảnh byte tương ứng từ tệp vào vùng đệm RAM cục bộ
                byte[] partData = new byte[currentPartSize];
                int totalRead = 0;
                while (totalRead < currentPartSize) {
                    int read = fis.read(partData, totalRead, currentPartSize - totalRead);
                    if (read == -1) break;
                    totalRead += read;
                }

                // Tính mã băm SHA-1 độc lập cho mảnh hiện tại (được Box yêu cầu để kiểm định phân đoạn)
                MessageDigest partDigest = MessageDigest.getInstance("SHA-1");
                partDigest.update(partData, 0, totalRead);
                String partSha1 = Base64.getEncoder().encodeToString(partDigest.digest());

                // Đồng thời cập nhật dữ liệu mảnh này vào hệ thống tính mã băm tổng thể tệp tin
                fullDigest.update(partData, 0, totalRead);

                // Đóng gói mảng byte phân đoạn dưới dạng Stream
                java.io.ByteArrayInputStream partStream = new java.io.ByteArrayInputStream(partData);
                // Khởi tạo Header đặc thù cho phân đoạn (gồm mã băm mảnh và khoảng byte chỉ định trong tệp gốc)
                UploadFilePartHeaders partHeaders = new UploadFilePartHeaders(
                        "sha=" + partSha1,
                        "bytes " + offset + "-" + (offset + totalRead - 1) + "/" + fileSize
                );

                // Thực thi tải phân đoạn lên máy chủ Box qua SDK
                UploadedPart uploadedPart = client.getChunkedUploads()
                        .uploadFilePart(sessionId, partStream, partHeaders);

                // Ghi nhận thông tin mảnh đã tải lên thành công để chuẩn bị cho bước Commit cuối cùng
                uploadedParts.add(uploadedPart.getPart());

                // Tính toán phần trăm tổng thể và cập nhật lên UI
                int percent = (int) (((partIndex + 1) * 100) / totalParts);
                throttledProgressUpdate(percent, fileName);

                Log.d(TAG, "Đã gửi thành công phân đoạn " + (partIndex + 1) + "/" + totalParts);
            }
        }

        // ── Bước 3: Hoàn tất (Commit) phiên làm việc ──
        String fullSha1 = Base64.getEncoder().encodeToString(fullDigest.digest());

        // Đóng gói danh sách các phân đoạn đã gửi lên thành công vào request commit
        CreateFileUploadSessionCommitRequestBody commitBody =
                new CreateFileUploadSessionCommitRequestBody(uploadedParts);

        // Tạo header commit chứa mã băm SHA-1 toàn vẹn của tệp gốc
        CreateFileUploadSessionCommitHeaders commitHeaders =
                new CreateFileUploadSessionCommitHeaders.Builder("sha=" + fullSha1)
                        .build();

        // Gửi yêu cầu hoàn tất phiên làm việc. Box sẽ tự động ghép nối các phân đoạn trên máy chủ của họ.
        client.getChunkedUploads().createFileUploadSessionCommit(sessionId, commitBody, commitHeaders);
        Log.i(TAG, "Quá trình tải lên phân đoạn đã hoàn tất và được ghép nối thành công: " + fileName);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Xử lý tiến độ và kiểm soát tốc độ gửi UI
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Đồng bộ tiến trình tải lên tới Hệ thống thông báo và Activity.
     * Throttling ngăn chặn việc quá tải luồng UI khi ứng dụng đọc tệp quá nhanh.
     *
     * @param percent Tiến độ phần trăm hiện tại (0 - 100).
     * @param fileName Tên của tệp tin đang được tải lên.
     */
    private void throttledProgressUpdate(int percent, String fileName) {
        long now = System.currentTimeMillis();
        boolean isEdge = (percent == 0 || percent == 100); // 0% và 100% luôn luôn được phát đi
        boolean hasChanged = (percent != lastReportedPercent); // Chỉ phát khi chỉ số có sự thay đổi
        // Cần ít nhất 300ms giữa các lần cập nhật giao diện
        boolean throttleExpired = (now - lastProgressUpdateTime >= Constants.PROGRESS_THROTTLE_MS);

        if (!hasChanged) return;
        if (!isEdge && !throttleExpired) return;

        lastReportedPercent = percent;
        lastProgressUpdateTime = now;

        // Cập nhật ngay thông tin phần trăm lên thông báo hệ thống (Foreground notification)
        updateNotificationProgress(fileName, percent);

        // Sử dụng LocalBroadcast để đẩy thông tin phần trăm ngầm về luồng UI Activity
        mainHandler.post(() -> {
            Intent progressIntent = new Intent(Constants.ACTION_UPLOAD_PROGRESS);
            progressIntent.putExtra(Constants.EXTRA_PROGRESS, percent);
            LocalBroadcastManager.getInstance(BoxUploadService.this)
                    .sendBroadcast(progressIntent);
        });
    }

    /**
     * Gửi tín hiệu hoàn tất thành công tải lên sang LocalBroadcast và cập nhật giao diện thông báo hệ thống.
     */
    private void reportComplete() {
        mainHandler.post(() -> {
            Intent intent = new Intent(Constants.ACTION_UPLOAD_COMPLETE);
            LocalBroadcastManager.getInstance(BoxUploadService.this).sendBroadcast(intent);
        });

        // Vẽ lại giao diện thông báo hệ thống thông báo tải lên hoàn tất tinh tế
        NotificationCompat.Builder completeNotif = new NotificationCompat.Builder(this, Constants.UPLOAD_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(getString(R.string.notif_upload_complete))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW);
        notificationManager.notify(Constants.UPLOAD_NOTIFICATION_ID + 1, completeNotif.build());
    }

    /**
     * Báo cáo thông tin lỗi trong tiến trình tải lên về cho Activity.
     *
     * @param message Nội dung thông điệp báo lỗi chi tiết.
     */
    private void reportError(String message) {
        mainHandler.post(() -> {
            Intent intent = new Intent(Constants.ACTION_UPLOAD_ERROR);
            intent.putExtra(Constants.EXTRA_ERROR_MSG, message);
            LocalBroadcastManager.getInstance(BoxUploadService.this).sendBroadcast(intent);
        });
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Tiện ích quản lý thông báo (Notification helpers)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Tạo Kênh thông báo hiển thị (Notification Channel) bắt buộc trên các dòng máy chạy Android Oreo+.
     */
    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    Constants.UPLOAD_CHANNEL_ID,
                    getString(R.string.upload_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.upload_channel_desc));
            channel.setShowBadge(false);
            notificationManager.createNotificationChannel(channel);
        }
    }

    /**
     * Khởi dựng đối tượng thông báo đầu tiên hiển thị thông tin tệp và tiến độ.
     *
     * @param fileName Tên của tệp tin.
     * @param progress Tiến độ khởi điểm.
     * @return Đối tượng {@link Notification} chạy nổi bật.
     */
    private Notification buildProgressNotification(String fileName, int progress) {
        notifBuilder = new NotificationCompat.Builder(this, Constants.UPLOAD_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(String.format(getString(R.string.notif_uploading), fileName))
                .setProgress(100, progress, false)
                .setOngoing(true) // Đặt thuộc tính không thể bị xóa tay bởi người dùng khi đang hoạt động
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW);
        return notifBuilder.build();
    }

    /**
     * Cập nhật chỉ số phần trăm tiến độ tải lên mới vào thông báo hệ thống đang chạy.
     *
     * @param fileName Tên của tệp tin.
     * @param progress Chỉ số phần trăm mới (0 - 100).
     */
    private void updateNotificationProgress(String fileName, int progress) {
        if (notifBuilder != null) {
            notifBuilder.setProgress(100, progress, false)
                    .setContentText(progress + "%");
            notificationManager.notify(Constants.UPLOAD_NOTIFICATION_ID, notifBuilder.build());
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Luồng dữ liệu tùy biến đo đạc (Counting stream)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Interface cung cấp sự kiện thay đổi phần trăm khi CountingInputStream đọc luồng dữ liệu tệp cục bộ.
     */
    interface ProgressListener {
        /**
         * Được gọi khi tệp tin truyền dữ liệu và phần trăm thay đổi.
         *
         * @param percent Giá trị phần trăm nguyên từ 0 tới 100.
         */
        void onProgress(int percent);
    }

    /**
     * Lớp kế thừa từ {@link java.io.FilterInputStream} chịu trách nhiệm đếm số lượng byte dữ liệu thực tế
     * được Box SDK kéo ra từ File Stream trong lúc gửi yêu cầu HTTP đi.
     */
    private static class CountingInputStream extends java.io.FilterInputStream {
        
        /** Kích thước tổng cộng của tệp tin cần tải lên */
        private final long totalBytes;

        /** Số lượng byte đã được đọc từ luồng tệp tin */
        private long bytesRead = 0;

        /** Đối tượng Callback lắng nghe sự kiện thay đổi */
        private final ProgressListener listener;

        /**
         * Khởi dựng luồng CountingInputStream.
         *
         * @param in Luồng dữ liệu {@link java.io.InputStream} tệp tin gốc.
         * @param totalBytes Kích thước tệp tin thực tế dạng byte.
         * @param listener Đối tượng callback {@link ProgressListener}.
         */
        protected CountingInputStream(java.io.InputStream in, long totalBytes, ProgressListener listener) {
            super(in);
            this.totalBytes = totalBytes;
            this.listener = listener;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                bytesRead++;
                reportProgress();
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = super.read(b, off, len);
            if (read != -1) {
                bytesRead += read;
                reportProgress();
            }
            return read;
        }

        /**
         * Thực hiện tính toán và báo cáo phần trăm tiến độ về cho Listener đã đăng ký.
         */
        private void reportProgress() {
            if (totalBytes > 0) {
                int percent = (int) ((bytesRead * 100) / totalBytes);
                listener.onProgress(percent);
            }
        }
    }
}
