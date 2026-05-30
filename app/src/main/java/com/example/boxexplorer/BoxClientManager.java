package com.example.boxexplorer;

import android.content.Context;
import android.util.Log;

import com.box.sdkgen.box.developertokenauth.BoxDeveloperTokenAuth;
import com.box.sdkgen.client.BoxClient;

/**
 * Lớp Singleton quản lý vòng đời và phiên làm việc của Box API Client.
 *
 * Để phục vụ mục đích kiểm thử nhanh, lớp này sử dụng Developer Token (mã cấu hình có thời hạn 60 phút
 * được lấy trực tiếp từ trang Box Developer Console). Trong môi trường Production thực tế, nên thay thế bằng
 * cơ chế xác thực đầy đủ OAuth 2.0 hoặc JWT xác thực từ phía máy chủ.
 *
 * Tính an toàn luồng (Thread-safety): Cần được khởi tạo một lần duy nhất từ lớp Application hoặc launcher Activity.
 */
public final class BoxClientManager {

    /** Tag ghi log cho lớp BoxClientManager */
    private static final String TAG = "BoxClientManager";

    /** Thực thể duy nhất (Instance) dạng volatile để đảm bảo tính nhất quán trên môi trường đa luồng */
    private static volatile BoxClientManager sInstance;

    /** Đối tượng BoxClient chính chủ từ Box Java SDK v10 dùng để tương tác với các tài nguyên trên Box */
    private BoxClient mClient;
    
    /** Lưu trữ Access Token thô dùng cho các cuộc gọi REST trực tiếp (ví dụ: Chunked upload) */
    private String mAccessToken;

    /**
     * Hàm dựng private để ngăn cản việc khởi tạo từ bên ngoài, thực thi đúng mẫu thiết kế Singleton.
     */
    private BoxClientManager() { /* singleton */ }

    /**
     * Lấy thực thể duy nhất của lớp BoxClientManager (Double-checked locking thread-safe).
     *
     * @return Thực thể duy nhất {@link BoxClientManager} của hệ thống.
     */
    public static BoxClientManager getInstance() {
        if (sInstance == null) {
            synchronized (BoxClientManager.class) {
                if (sInstance == null) {
                    sInstance = new BoxClientManager();
                }
            }
        }
        return sInstance;
    }

    // ──────────────────────────────────────────────
    // Khởi tạo Client
    // ──────────────────────────────────────────────

    /**
     * Khởi tạo Box Client bằng Developer Token được cung cấp.
     * Phương thức này cần được gọi một lần duy nhất khi ứng dụng khởi chạy (ví dụ: trong MainActivity.onCreate).
     *
     * @param context Context của ứng dụng (tránh truyền Activity context trực tiếp để ngăn chặn rò rỉ bộ nhớ - memory leak).
     * @param developerToken Mã Developer Token hợp lệ lấy từ Box Developer Console.
     */
    public void init(Context context, String developerToken) {
        // Lưu trữ lại Access Token thô để sử dụng cho các REST API thô sau này
        mAccessToken = developerToken;

        // Khởi tạo đối tượng xác thực Developer Token chuyên dụng của Box SDK v10
        BoxDeveloperTokenAuth auth = new BoxDeveloperTokenAuth(developerToken);

        // Tạo mới đối tượng BoxClient từ đối tượng xác thực đã cấu hình
        mClient = new BoxClient(auth);
        Log.i(TAG, "Box client đã được khởi tạo thành công bằng developer token.");
    }

    // ──────────────────────────────────────────────
    // Các phương thức truy xuất (Accessors)
    // ──────────────────────────────────────────────

    /**
     * Trả về thực thể BoxClient đang hoạt động để gửi các yêu cầu API.
     *
     * @return Đối tượng {@link BoxClient} đã được thiết lập xác thực.
     * @throws IllegalStateException nếu chưa gọi phương thức {@link #init} trước đó.
     */
    public BoxClient getClient() {
        if (mClient == null) {
            throw new IllegalStateException("Vui lòng gọi BoxClientManager.init() trước khi truy cập client.");
        }
        return mClient;
    }

    /**
     * Trả về Access Token thô hiện tại. Rất hữu ích cho các cuộc gọi REST API trực tiếp
     * (ví dụ: chunked upload hoặc các kết nối HTTP tùy biến bypass qua lớp SDK).
     *
     * @return Chuỗi mã Access Token hiện thời dưới dạng {@link String}.
     * @throws IllegalStateException nếu chưa gọi phương thức {@link #init} trước đó.
     */
    public String getAccessToken() {
        if (mAccessToken == null) {
            throw new IllegalStateException("Vui lòng gọi BoxClientManager.init() trước khi truy cập token.");
        }
        return mAccessToken;
    }

    /**
     * Kiểm tra xem Box Client đã được khởi tạo thành công hay chưa.
     *
     * @return {@code true} nếu đã khởi tạo và sẵn sàng sử dụng, ngược lại {@code false}.
     */
    public boolean isInitialised() {
        return mClient != null;
    }
}
