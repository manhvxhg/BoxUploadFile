package com.example.boxexplorer;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.recyclerview.widget.DividerItemDecoration;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.box.sdkgen.client.BoxClient;
import com.box.sdkgen.schemas.filefull.FileFull;
import com.box.sdkgen.schemas.folderfull.FolderFull;
import com.box.sdkgen.schemas.item.Item;
import com.box.sdkgen.schemas.items.Items;
import com.box.sdkgen.managers.folders.GetFolderItemsQueryParams;
import com.google.android.material.appbar.MaterialToolbar;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Activity chính chịu trách nhiệm quản lý và hiển thị trình khám phá thư mục từ dịch vụ đám mây Box.
 *
 * Luồng hoạt động chính:
 *  1. Tải toàn bộ nội dung của thư mục gốc trên Box (ID mặc định "0") sử dụng luồng nền (ExecutorService).
 *  2. Hiển thị danh sách các thư mục con và tệp tin trong RecyclerView, có phân biệt giao diện rõ ràng.
 *  3. Nhấn vào thư mục con sẽ thực hiện di chuyển sâu hơn (drill-down) và lưu lại lịch sử thư mục cha (Back-stack).
 *  4. Nhấn vào tệp tin sẽ tải xuống thư mục đệm cục bộ, sau đó mở bằng ứng dụng bên ngoài qua FileProvider URI.
 *  5. Khi quay lại từ trình biên tập bên ngoài (onActivityResult), kiểm tra xem tệp tin đã bị thay đổi hay chưa,
 *     nếu có sẽ tự động kích hoạt tiến trình đẩy tệp lên Box qua Foreground Service (BoxUploadService).
 *  6. Đăng ký BroadcastReceiver để liên tục cập nhật tiến độ tải lên thời gian thực lên giao diện.
 */
public class MainActivity extends AppCompatActivity implements BoxItemAdapter.OnItemClickListener {

    /** Tag ghi log cho lớp MainActivity */
    private static final String TAG = "MainActivity";

    /** Mã yêu cầu quyền gửi thông báo */
    private static final int PERMISSION_NOTIFICATION = 2001;

    // ── Giao diện người dùng (UI Components) ──
    
    /** Thanh công cụ Toolbar hiển thị tên thư mục hiện tại */
    private MaterialToolbar toolbar;

    /** Danh sách RecyclerView chứa các thư mục và tệp */
    private RecyclerView rvItems;

    /** Layout kéo để làm mới danh sách thư mục hiện hành */
    private SwipeRefreshLayout swipeRefresh;

    /** Progress quay tròn biểu thị tiến trình đang nạp dữ liệu thư mục */
    private ProgressBar progressLoading;

    /** Dòng chữ thông báo khi thư mục hiện tại trống */
    private TextView tvEmpty;

    /** Khối chứa thông báo tiến trình đẩy tệp tin đang biên tập lên Box */
    private LinearLayout uploadProgressContainer;

    /** Progress bar hiển thị phần trăm tải lên */
    private ProgressBar progressUpload;

    /** Trạng thái hiển thị văn bản về tiến độ tải lên */
    private TextView tvUploadStatus;

    /** Văn bản số hiển thị chính xác % tiến trình */
    private TextView tvUploadPercent;

    // ── Lưu trữ dữ liệu & Trạng thái điều hướng ──
    
    /** Adapter gán dữ liệu cho RecyclerView */
    private BoxItemAdapter adapter;

    /** Ngăn xếp lưu trữ lịch sử ID các thư mục cha để quay lại khi nhấn Back */
    private final Deque<String> folderStack = new ArrayDeque<>();

    /** Ngăn xếp lưu trữ lịch sử tiêu đề các thư mục cha tương ứng */
    private final Deque<String> folderNameStack = new ArrayDeque<>();

    /** ID của thư mục hiện tại đang được duyệt */
    private String currentFolderId = Constants.ROOT_FOLDER_ID;

    // ── Xử lý đa luồng (Concurrency) ──
    
    /** Dịch vụ quản lý các tác vụ nền tránh block luồng giao diện chính */
    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    /** Handler liên kết trực tiếp với luồng chính UI để cập nhật giao diện */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // ── Theo dõi chỉnh sửa tệp cục bộ ──
    
    /** Đối tượng file tạm lưu tệp đang chỉnh sửa cục bộ */
    private File editingFile;

    /** Dấu mốc thời gian sửa đổi cuối cùng trước khi mở tệp qua ứng dụng ngoài */
    private long editingFileTimestamp;

    /** ID của tệp tin tương ứng trên đám mây Box */
    private String editingBoxFileId;

    /** Tên tệp tin được tải xuống để biên tập */
    private String editingBoxFileName;

    /** ID thư mục cha của tệp tin đang được mở để biên tập */
    private String editingParentFolderId;

    // ── Broadcast receiver lắng nghe tiến trình tải lên ──
    
    /** Đối tượng BroadcastReceiver thu nhận sự kiện cập nhật tiến trình */
    private BroadcastReceiver uploadReceiver;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Vòng đời ứng dụng (Lifecycle)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Yêu cầu quyền gửi thông báo thông tin (POST_NOTIFICATIONS) trên thiết bị chạy Android 13 (API 33)+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        PERMISSION_NOTIFICATION);
            }
        }

        bindViews();            // Ánh xạ giao diện
        setupToolbar();         // Thiết lập thanh công cụ điều hướng
        setupRecyclerView();    // Cấu hình RecyclerView hiển thị danh sách
        setupSwipeRefresh();    // Thiết lập tính năng kéo xuống để làm mới (pull-to-refresh)
        registerUploadReceiver(); // Đăng ký bộ thu nhận sự kiện tiến trình tải lên

        // Khởi tạo Box Client bằng Developer Token nếu lớp quản lý chưa được cài đặt
        if (!BoxClientManager.getInstance().isInitialised()) {
            BoxClientManager.getInstance().init(
                    getApplicationContext(), Constants.DEVELOPER_TOKEN);
        }

        // Thực hiện tải thư mục gốc mặc định
        loadFolder(Constants.ROOT_FOLDER_ID, "Box Explorer");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Hủy đăng ký bộ thu nhận sự kiện để tránh rò rỉ bộ nhớ khi Activity bị phá hủy
        if (uploadReceiver != null) {
            LocalBroadcastManager.getInstance(this).unregisterReceiver(uploadReceiver);
        }
        executor.shutdown(); // Giải phóng hàng đợi Executor nền
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Liên kết & thiết lập View
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Ánh xạ toàn bộ các View thành phần từ giao diện XML sang mã Java.
     */
    private void bindViews() {
        toolbar = findViewById(R.id.toolbar);
        rvItems = findViewById(R.id.rv_box_items);
        swipeRefresh = findViewById(R.id.swipe_refresh);
        progressLoading = findViewById(R.id.progress_loading);
        tvEmpty = findViewById(R.id.tv_empty);
        uploadProgressContainer = findViewById(R.id.upload_progress_container);
        progressUpload = findViewById(R.id.progress_upload);
        tvUploadStatus = findViewById(R.id.tv_upload_status);
        tvUploadPercent = findViewById(R.id.tv_upload_percent);
    }

    /**
     * Thiết lập cấu hình thanh Toolbar và gán sự kiện click cho nút điều hướng quay lại.
     */
    private void setupToolbar() {
        setSupportActionBar(toolbar);
        toolbar.setTitle("Box Explorer");
        // Gắn sự kiện click vào nút quay lại trên thanh Toolbar
        toolbar.setNavigationOnClickListener(v -> onBackPressed());
    }

    /**
     * Khởi tạo RecyclerView, LayoutManager, Adapter và kẻ ngang chia phần tử danh sách.
     */
    private void setupRecyclerView() {
        adapter = new BoxItemAdapter();
        adapter.setOnItemClickListener(this);

        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        rvItems.setLayoutManager(layoutManager);
        rvItems.setAdapter(adapter);
        // Thêm đường phân cách kẻ ngang tinh tế giữa các mục trong danh sách
        rvItems.addItemDecoration(new DividerItemDecoration(this, DividerItemDecoration.VERTICAL));
    }

    /**
     * Khởi tạo thanh kéo SwipeRefreshLayout và cấu hình màu sắc biểu thị trạng thái làm mới.
     */
    private void setupSwipeRefresh() {
        // Đặt bảng màu gradient xoay vòng cho vòng quay tải SwipeRefreshLayout
        swipeRefresh.setColorSchemeResources(R.color.primary, R.color.accent);
        swipeRefresh.setOnRefreshListener(() -> loadFolder(currentFolderId, null));
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Đăng ký bộ thu nhận thông tin tiến trình tải lên
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Đăng ký LocalBroadcast để theo dõi trạng thái tải lên từ BoxUploadService cục bộ.
     * Giải pháp này giữ cho Activity và Foreground Service hoạt động tách biệt, chống rò rỉ bộ nhớ.
     */
    private void registerUploadReceiver() {
        uploadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;

                switch (intent.getAction()) {
                    case Constants.ACTION_UPLOAD_PROGRESS:
                        // Cập nhật phần trăm tiến trình lên thanh Progress Bar của giao diện
                        int progress = intent.getIntExtra(Constants.EXTRA_PROGRESS, 0);
                        showUploadProgress(progress);
                        break;
                    case Constants.ACTION_UPLOAD_COMPLETE:
                        // Xử lý khi tải lên hoàn thành thành công
                        onUploadComplete();
                        break;
                    case Constants.ACTION_UPLOAD_ERROR:
                        // Xử lý khi tải lên bị lỗi
                        String msg = intent.getStringExtra(Constants.EXTRA_ERROR_MSG);
                        onUploadError(msg);
                        break;
                }
            }
        };

        // Lọc và chỉ đăng ký các hành động phát sóng nội bộ liên quan đến việc tải lên
        IntentFilter filter = new IntentFilter();
        filter.addAction(Constants.ACTION_UPLOAD_PROGRESS);
        filter.addAction(Constants.ACTION_UPLOAD_COMPLETE);
        filter.addAction(Constants.ACTION_UPLOAD_ERROR);
        LocalBroadcastManager.getInstance(this).registerReceiver(uploadReceiver, filter);
    }

    /**
     * Cập nhật và hiển thị phần trăm tiến độ tải tệp tin đang chỉnh sửa lên khung tiến trình.
     *
     * @param percent Số nguyên biểu diễn tiến độ phần trăm (0 - 100).
     */
    private void showUploadProgress(int percent) {
        uploadProgressContainer.setVisibility(View.VISIBLE);
        progressUpload.setProgress(percent);
        tvUploadPercent.setText(percent + "%");
        tvUploadStatus.setText("Uploading " + (editingBoxFileName != null ? editingBoxFileName : "file") + "…");
    }

    /**
     * Được gọi khi tệp tin được tải lên thành công hoàn toàn. Tự động ẩn khung tiến trình và refresh lại thư mục.
     */
    private void onUploadComplete() {
        uploadProgressContainer.setVisibility(View.GONE);
        Toast.makeText(this, "Upload complete ✓", Toast.LENGTH_SHORT).show();
        // Làm mới thư mục hiện tại để hiển thị phiên bản tệp mới nhất vừa được tải lên thành công
        loadFolder(currentFolderId, null);
    }

    /**
     * Được gọi khi tệp tin tải lên gặp lỗi. Ẩn thanh tiến trình và thông báo lỗi.
     *
     * @param errorMsg Thông điệp lỗi dưới dạng chuỗi {@link String}.
     */
    private void onUploadError(String errorMsg) {
        uploadProgressContainer.setVisibility(View.GONE);
        Toast.makeText(this, "Upload failed: " + errorMsg, Toast.LENGTH_LONG).show();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Xử lý nút quay lại (Back navigation)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Override
    public void onBackPressed() {
        // Nếu ngăn xếp không trống, nghĩa là người dùng đang duyệt thư mục con sâu hơn thư mục gốc
        if (!folderStack.isEmpty()) {
            // Lấy ID và Tên của thư mục cha trước đó ra khỏi ngăn xếp
            currentFolderId = folderStack.pop();
            String parentName = folderNameStack.isEmpty() ? "Box Explorer" : folderNameStack.pop();
            // Nạp lại thư mục cha
            loadFolder(currentFolderId, parentName);
        } else {
            // Nếu đã ở thư mục gốc, thoát ứng dụng theo hành vi mặc định của hệ thống
            super.onBackPressed();
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Nạp nội dung thư mục từ Box API
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Tải các mục nằm trong thư mục đám mây chỉ định trên một luồng nền.
     * Sau đó chuyển hướng dữ liệu đã định dạng về luồng chính hiển thị qua Handler.
     *
     * @param folderId ID của thư mục trên Box cần nạp.
     * @param folderName Tên tiêu đề của thư mục hiển thị trên Toolbar (nếu là null, giữ nguyên tiêu đề cũ).
     */
    private void loadFolder(String folderId, @Nullable String folderName) {
        currentFolderId = folderId;

        // Kích hoạt giao diện hiển thị trạng thái đang tải (Loading)
        progressLoading.setVisibility(View.VISIBLE);
        tvEmpty.setVisibility(View.GONE);

        if (folderName != null) {
            toolbar.setTitle(folderName);
            // Hiển thị nút quay lại trên thanh điều hướng nếu người dùng rời khỏi thư mục gốc
            if (!folderId.equals(Constants.ROOT_FOLDER_ID)) {
                toolbar.setNavigationIcon(R.drawable.ic_chevron_right); // Xoay góc icon bằng mã lập trình
                if (getSupportActionBar() != null) {
                    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
                }
            } else {
                // Ở thư mục gốc thì ẩn hẳn nút quay lại
                if (getSupportActionBar() != null) {
                    getSupportActionBar().setDisplayHomeAsUpEnabled(false);
                }
            }
        }

        // Đẩy tác vụ truy cập API Box vào Executor để xử lý ngầm tránh gây treo luồng giao diện chính (ANR)
        executor.execute(() -> {
            try {
                // Lấy đối tượng BoxClient đã xác thực từ lớp quản lý Client
                BoxClient client = BoxClientManager.getInstance().getClient();

                // Tạo đối tượng tham chiếu truy vấn để chỉ định rõ các thuộc tính cần tải về (tối ưu hóa băng thông truyền dữ liệu)
                GetFolderItemsQueryParams queryParams = new GetFolderItemsQueryParams.Builder()
                        .fields(java.util.Arrays.asList("name", "size", "modified_at", "type"))
                        .build();

                // Gọi tài nguyên lấy thông tin danh sách tệp thuộc thư mục chỉ định qua SDK v10
                Items items = client.getFolders().getFolderItems(folderId, queryParams);

                // Gom nhóm dữ liệu: Đưa tất cả các thư mục lên trước, tệp tin theo sau giúp giao diện sạch và dễ quản lý hơn
                List<Item> folders = new ArrayList<>();
                List<Item> files = new ArrayList<>();
                for (Item item : items.getEntries()) {
                    if (item.isFolderFull()) {
                        folders.add(item);
                    } else {
                        files.add(item);
                    }
                }
                folders.addAll(files);
                final List<Item> allItems = folders;

                // Gửi dữ liệu thu nhận được về luồng chính UI để cập nhật lại RecyclerView
                mainHandler.post(() -> {
                    adapter.setItems(allItems);
                    progressLoading.setVisibility(View.GONE);
                    swipeRefresh.setRefreshing(false);
                    tvEmpty.setVisibility(allItems.isEmpty() ? View.VISIBLE : View.GONE);
                });

            } catch (Exception e) {
                Log.e(TAG, "Lỗi khi nạp nội dung thư mục " + folderId, e);
                mainHandler.post(() -> {
                    progressLoading.setVisibility(View.GONE);
                    swipeRefresh.setRefreshing(false);
                    Toast.makeText(MainActivity.this,
                            "Lỗi khi tải thư mục: " + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Các sự kiện callback khi nhấn vào phần tử danh sách
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Override
    public void onFolderClick(FolderFull folder) {
        // Đẩy thông tin ID và tiêu đề thư mục cha hiện tại vào ngăn xếp lưu trữ lịch sử điều hướng
        folderStack.push(currentFolderId);
        folderNameStack.push(toolbar.getTitle() != null ? toolbar.getTitle().toString() : "");
        // Di chuyển sâu hơn vào thư mục vừa nhấn
        loadFolder(folder.getId(), folder.getName());
    }

    @Override
    public void onFileClick(FileFull file) {
        Toast.makeText(this, "Downloading " + file.getName() + "…", Toast.LENGTH_SHORT).show();
        // Bắt đầu tiến trình tải xuống tệp và mở bằng ứng dụng tương thích ngoài
        downloadAndOpen(file);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Tải xuống tệp → Mở bằng Trình chỉnh sửa cục bộ của bên thứ ba
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Tải tệp chỉ định từ dịch vụ Box về vùng đệm ứng dụng cục bộ (getCacheDir()/box_files/),
     * sau đó khởi động một Intent có cờ ACTION_EDIT hoặc ACTION_VIEW với FileProvider content URI.
     *
     * @param boxFile Đối tượng tệp tin {@link FileFull} cần tải và biên tập.
     */
    private void downloadAndOpen(FileFull boxFile) {
        executor.execute(() -> {
            try {
                // Tạo thư mục lưu trữ đệm an toàn bên trong getCacheDir()
                File cacheDir = new File(getCacheDir(), Constants.CACHE_SUBDIR);
                if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                    throw new RuntimeException("Không thể khởi tạo thư mục lưu trữ tạm");
                }

                // Cấu hình file đích lưu cục bộ
                File localFile = new File(cacheDir, boxFile.getName());

                // Thực hiện tiến trình tải xuống tệp từ đám mây Box sử dụng luồng chính chủ của Box SDK v10
                BoxClient client = BoxClientManager.getInstance().getClient();
                try (OutputStream os = new FileOutputStream(localFile)) {
                    // DownloadsManager hỗ trợ ghi trực tiếp luồng tải xuống vào OutputStream cực kỳ tối ưu
                    client.getDownloads().downloadFileToOutputStream(boxFile.getId(), os);
                }

                Log.i(TAG, "Đã tải xuống thành công tệp " + boxFile.getName() + " (" + localFile.length() + " bytes)");

                // Lưu lại trạng thái tệp tin hiện tại để theo dõi việc thay đổi dữ liệu khi quay về Activity
                editingFile = localFile;
                editingFileTimestamp = localFile.lastModified(); // Lưu dấu vết mốc thời gian sửa đổi tệp gần nhất
                editingBoxFileId = boxFile.getId();
                editingBoxFileName = boxFile.getName();
                editingParentFolderId = currentFolderId;

                // Gửi yêu cầu mở tệp cục bộ bằng các chương trình phù hợp bên ngoài lên luồng UI
                mainHandler.post(() -> openFileWithExternalApp(localFile));

            } catch (Exception e) {
                Log.e(TAG, "Lỗi tải xuống tệp tin: " + boxFile.getName(), e);
                mainHandler.post(() -> Toast.makeText(MainActivity.this,
                        "Lỗi tải xuống: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    /**
     * Mở tệp cục bộ sử dụng các ứng dụng hệ thống của bên thứ ba bằng ACTION_VIEW hoặc ACTION_EDIT.
     * Sử dụng FileProvider của Android để sinh content:// URI nhằm đảm bảo an toàn bảo mật trên Android 7.0+.
     *
     * @param file Đối tượng {@link File} tệp đệm cục bộ đã tải hoàn tất.
     */
    private void openFileWithExternalApp(File file) {
        try {
            // Sinh URI an toàn thông qua FileProvider đã cấu hình trong AndroidManifest.xml
            Uri contentUri = FileProvider.getUriForFile(this,
                    getPackageName() + ".fileprovider", file);

            // Xác định định dạng tệp (MIME type) từ phần mở rộng để hệ thống tìm trình đọc tương ứng
            String extension = getFileExtension(file.getName());
            String mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            if (mimeType == null) {
                mimeType = "application/octet-stream"; // Kiểu nhị phân chung mặc định
            }

            // Ưu tiên sử dụng hành động sửa đổi tệp trực tiếp (ACTION_EDIT)
            Intent editIntent = new Intent(Intent.ACTION_EDIT);
            editIntent.setDataAndType(contentUri, mimeType);
            // Gấp quyền truy cập đọc/ghi tạm thời cho ứng dụng bên thứ ba mở tệp tin này
            editIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

            // Kiểm tra xem thiết bị hiện tại có phần mềm nào có thể xử lý hành động ACTION_EDIT hay không
            if (editIntent.resolveActivity(getPackageManager()) != null) {
                startActivityForResult(editIntent, Constants.REQUEST_EDIT_FILE);
            } else {
                // Phương án dự phòng: Sử dụng ACTION_VIEW nếu không tìm thấy ứng dụng biên tập ACTION_EDIT tương thích
                Intent viewIntent = new Intent(Intent.ACTION_VIEW);
                viewIntent.setDataAndType(contentUri, mimeType);
                viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                startActivityForResult(viewIntent, Constants.REQUEST_EDIT_FILE);
            }
        } catch (Exception e) {
            Log.e(TAG, "Không thể mở tệp", e);
            Toast.makeText(this, "Không tìm thấy phần mềm phù hợp để mở định dạng tệp này", Toast.LENGTH_LONG).show();
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Tự động đẩy tệp lên khi trở về từ Trình chỉnh sửa cục bộ
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        // Kiểm tra xem phản hồi có phải là phản hồi trở về từ Trình biên tập tệp đệm ngoài hay không
        if (requestCode == Constants.REQUEST_EDIT_FILE && editingFile != null) {
            // So sánh dấu vết thời gian thay đổi cục bộ hiện tại với mốc cũ trước khi mở tệp
            long newTimestamp = editingFile.lastModified();
            boolean wasModified = (newTimestamp != editingFileTimestamp) && editingFile.exists();

            Log.i(TAG, "Quay lại từ trình chỉnh sửa ngoài. Phát hiện thay đổi=" + wasModified
                    + " (Mốc cũ=" + editingFileTimestamp + ", Mốc mới=" + newTimestamp + ")");

            if (wasModified) {
                // Nếu tệp bị thay đổi nội dung, lập tức thông báo và kích hoạt Foreground Service để đẩy tệp lên Box
                Toast.makeText(this, "Phát hiện nội dung tệp thay đổi, đang tự động đồng bộ lên Box…", Toast.LENGTH_SHORT).show();
                startUploadService();
            } else {
                Log.i(TAG, "Tệp không bị thay đổi nội dung, bỏ qua tiến trình tải lên.");
            }
        }
    }

    /**
     * Bắt đầu chạy dịch vụ chạy ngầm nổi bật (Foreground Service) để tải tệp đã thay đổi lên hệ thống Box.
     */
    private void startUploadService() {
        Intent serviceIntent = new Intent(this, BoxUploadService.class);
        // Truyền các thông tin tham số cấu hình tệp tin chỉnh sửa cục bộ sang dịch vụ dịch chuyển
        serviceIntent.putExtra(Constants.EXTRA_FILE_PATH, editingFile.getAbsolutePath());
        serviceIntent.putExtra(Constants.EXTRA_BOX_FILE_ID, editingBoxFileId);
        serviceIntent.putExtra(Constants.EXTRA_BOX_FILE_NAME, editingBoxFileName);
        serviceIntent.putExtra(Constants.EXTRA_BOX_PARENT_FOLDER_ID, editingParentFolderId);

        // startForegroundService là yêu cầu bắt buộc khi chạy Foreground Service từ Android Oreo (API 26) trở lên
        ContextCompat.startForegroundService(this, serviceIntent);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Các tiện ích bổ trợ (Utilities)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Trả về phần mở rộng của tên tệp tin (ví dụ: "txt", "pdf").
     *
     * @param fileName Tên tệp tin dạng {@link String}.
     * @return Phần mở rộng tệp đã được viết thường hoặc chuỗi rỗng nếu không có.
     */
    private static String getFileExtension(String fileName) {
        if (fileName == null) return "";
        int dotIndex = fileName.lastIndexOf('.');
        return (dotIndex >= 0) ? fileName.substring(dotIndex + 1).toLowerCase(java.util.Locale.US) : "";
    }
}
