package com.example.boxexplorer;

import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.box.sdkgen.schemas.filefull.FileFull;
import com.box.sdkgen.schemas.folderfull.FolderFull;
import com.box.sdkgen.schemas.item.Item;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Adapter RecyclerView quản lý việc hiển thị danh sách các mục trong thư mục trên Box.
 *
 * Phân biệt trực quan giữa thư mục (icon màu hổ phách + mũi tên chỉ hướng) và tệp tin
 * (icon màu xám + hiển thị kích thước tệp). Hỗ trợ các sự kiện nhấn cho cả hai loại mục.
 */
public class BoxItemAdapter extends RecyclerView.Adapter<BoxItemAdapter.ItemViewHolder> {

    /** Giao diện lắng nghe sự kiện khi người dùng click vào mục trong danh sách. */
    public interface OnItemClickListener {
        /**
         * Được gọi khi người dùng click vào một thư mục Box.
         *
         * @param folder Đối tượng {@link FolderFull} tương ứng với thư mục được chọn.
         */
        void onFolderClick(FolderFull folder);

        /**
         * Được gọi khi người dùng click vào một tệp tin Box.
         *
         * @param file Đối tượng {@link FileFull} tương ứng với tệp tin được chọn.
         */
        void onFileClick(FileFull file);
    }

    /** Danh sách lưu trữ các mục dữ liệu hiện tại (thư mục, tệp tin) hiển thị trên RecyclerView */
    private final List<Item> mItems = new ArrayList<>();

    /** Đối tượng lắng nghe sự kiện click từ phía Activity */
    private OnItemClickListener mListener;

    /** Định dạng ngày hiển thị thân thiện với người dùng */
    private static final SimpleDateFormat DATE_FMT =
            new SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.US);

    // ──────────────────────────────────────────────
    // Public API
    // ──────────────────────────────────────────────

    /**
     * Thiết lập listener lắng nghe sự kiện click trên từng hàng phần tử.
     *
     * @param listener Giao diện callback {@link OnItemClickListener} xử lý sự kiện click.
     */
    public void setOnItemClickListener(OnItemClickListener listener) {
        mListener = listener;
    }

    /**
     * Cập nhật toàn bộ dữ liệu mới cho danh sách hiển thị và yêu cầu vẽ lại.
     *
     * @param items Danh sách {@link List} chứa các {@link Item} lấy từ Box API.
     */
    public void setItems(List<Item> items) {
        mItems.clear();
        if (items != null) {
            mItems.addAll(items);
        }
        notifyDataSetChanged(); // Yêu cầu vẽ lại toàn bộ danh sách
    }

    // ──────────────────────────────────────────────
    // Các phương thức RecyclerView.Adapter ghi đè
    // ──────────────────────────────────────────────

    @NonNull
    @Override
    public ItemViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        // Tạo view hiển thị cho mỗi hàng từ layout item_box_item.xml
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_box_item, parent, false);
        return new ItemViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ItemViewHolder holder, int position) {
        // Lấy dữ liệu item tại vị trí chỉ định và bind vào ViewHolder tương ứng
        Item item = mItems.get(position);
        holder.bind(item);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    // ──────────────────────────────────────────────
    // ViewHolder định nghĩa
    // ──────────────────────────────────────────────

    /**
     * ViewHolder nắm giữ và tái sử dụng các View thành phần cho từng hàng của danh sách RecyclerView.
     */
    class ItemViewHolder extends RecyclerView.ViewHolder {

        /** Icon biểu thị kiểu tệp tin hoặc thư mục */
        private final ImageView ivIcon;

        /** Tiêu đề tên của phần tử Box */
        private final TextView tvName;

        /** Dòng mô tả chi tiết: dung lượng tệp tin hoặc ngày cập nhật sửa đổi gần nhất */
        private final TextView tvDetails;

        /** Mũi tên chỉ hướng sang phải dành riêng cho hàng kiểu thư mục */
        private final ImageView ivChevron;

        /**
         * Hàm dựng của ViewHolder, ánh xạ các view thành phần từ giao diện XML.
         *
         * @param itemView View gốc của một hàng trong RecyclerView.
         */
        ItemViewHolder(@NonNull View itemView) {
            super(itemView);
            ivIcon = itemView.findViewById(R.id.iv_icon);
            tvName = itemView.findViewById(R.id.tv_name);
            tvDetails = itemView.findViewById(R.id.tv_details);
            ivChevron = itemView.findViewById(R.id.iv_chevron);
        }

        /**
         * Ràng buộc dữ liệu từ đối tượng Item SDK v10 vào các View hiển thị tương ứng.
         *
         * @param item Đối tượng {@link Item} chứa dữ liệu gốc cần biểu diễn.
         */
        void bind(Item item) {
            // Lấy tên trực tiếp từ Item chung
            tvName.setText(item.getName());

            // Phân biệt mục này là thư mục (Folder) hay tệp tin (File) bằng cách sử dụng các phương thức Union của SDK v10
            boolean isFolder = item.isFolderFull();

            // Cấu hình giao diện và xử lý khác biệt dựa trên kiểu dữ liệu của Item
            if (isFolder) {
                // Đặt icon thư mục màu hổ phách và hiển thị nút mũi tên chỉ hướng sang phải
                ivIcon.setImageResource(R.drawable.ic_folder);
                ivChevron.setVisibility(View.VISIBLE);

                // Lấy đối tượng FolderFull thực tế từ đối tượng Union
                FolderFull folder = item.getFolderFull();
                Date modifiedDate = null;
                // Chuyển đổi định dạng thời gian OffsetDateTime (mặc định của SDK v10) sang java.util.Date kế thừa
                if (folder != null && folder.getModifiedAt() != null) {
                    modifiedDate = Date.from(folder.getModifiedAt().toInstant());
                }

                // Hiển thị ngày sửa đổi lần cuối làm thông tin chi tiết của thư mục
                tvDetails.setText(modifiedDate != null
                        ? "Modified " + DATE_FMT.format(modifiedDate)
                        : "Folder");
            } else {
                // Đặt icon tệp tin màu xám và ẩn nút mũi tên chỉ hướng
                ivIcon.setImageResource(R.drawable.ic_file);
                ivChevron.setVisibility(View.GONE);

                // Tạo nội dung thông tin chi tiết: kích thước tệp kèm theo ngày sửa đổi lần cuối
                StringBuilder sb = new StringBuilder();
                Date modifiedDate = null;

                // Lấy đối tượng FileFull thực tế từ đối tượng Union
                if (item.isFileFull()) {
                    FileFull file = item.getFileFull();
                    if (file != null) {
                        // Lấy kích thước tệp tin (đơn vị byte) và format sang dạng đọc dễ hiểu (ví dụ: KB, MB)
                        long size = file.getSize() != null ? file.getSize() : 0L;
                        sb.append(Formatter.formatShortFileSize(itemView.getContext(), size));

                        // Chuyển đổi định dạng thời gian từ OffsetDateTime sang java.util.Date
                        if (file.getModifiedAt() != null) {
                            modifiedDate = Date.from(file.getModifiedAt().toInstant());
                        }
                    }
                }

                // Ghép nối ngày sửa đổi vào chuỗi thông tin chi tiết nếu có dữ liệu hợp lệ
                if (modifiedDate != null) {
                    if (sb.length() > 0) sb.append("  •  ");
                    sb.append(DATE_FMT.format(modifiedDate));
                }
                tvDetails.setText(sb.toString());
            }

            // Thiết lập sự kiện click vào phần tử trong danh sách
            itemView.setOnClickListener(v -> {
                if (mListener == null) return;
                
                // Phân phối sự kiện click đến đúng hàm callback tương ứng với kiểu mục
                if (isFolder && item.isFolderFull()) {
                    mListener.onFolderClick(item.getFolderFull());
                } else if (item.isFileFull()) {
                    mListener.onFileClick(item.getFileFull());
                }
            });
        }
    }
}
