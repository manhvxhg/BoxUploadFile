package com.example.boxexplorer;

/**
 * Central constants used across the application.
 */
public final class Constants {

    private Constants() { /* no-op */ }

    // ──────────────────────────────────────────────
    // Box API
    // ──────────────────────────────────────────────

    /** Replace with your own Developer Token from https://app.box.com/developers/console */
    public static final String DEVELOPER_TOKEN = "YOUR_DEVELOPER_TOKEN_HERE";

    /** The root folder ID in Box is always "0". */
    public static final String ROOT_FOLDER_ID = "0";

    /** Box API upload base URL (used for chunked upload REST calls). */
    public static final String BOX_UPLOAD_BASE = "https://upload.box.com/api/2.0";

    /** Box API base URL. */
    public static final String BOX_API_BASE = "https://api.box.com/2.0";

    // ──────────────────────────────────────────────
    // Upload Service
    // ──────────────────────────────────────────────

    /** Notification channel ID for upload progress. */
    public static final String UPLOAD_CHANNEL_ID = "box_upload_channel";

    /** Notification ID for the foreground service. */
    public static final int UPLOAD_NOTIFICATION_ID = 9001;

    /** Intent extras for BoxUploadService. */
    public static final String EXTRA_FILE_PATH = "extra_file_path";
    public static final String EXTRA_BOX_FILE_ID = "extra_box_file_id";
    public static final String EXTRA_BOX_FILE_NAME = "extra_box_file_name";
    public static final String EXTRA_BOX_PARENT_FOLDER_ID = "extra_box_parent_folder_id";

    /** Broadcast actions for upload progress communication. */
    public static final String ACTION_UPLOAD_PROGRESS = "com.example.boxexplorer.UPLOAD_PROGRESS";
    public static final String ACTION_UPLOAD_COMPLETE = "com.example.boxexplorer.UPLOAD_COMPLETE";
    public static final String ACTION_UPLOAD_ERROR = "com.example.boxexplorer.UPLOAD_ERROR";

    public static final String EXTRA_PROGRESS = "extra_progress";
    public static final String EXTRA_ERROR_MSG = "extra_error_msg";

    // ──────────────────────────────────────────────
    // Chunked Upload
    // ──────────────────────────────────────────────

    /** 8 MB part size for chunked upload (Box minimum is 5 MB, recommended 8 MB). */
    public static final int CHUNK_SIZE = 8 * 1024 * 1024;

    /** Threshold above which we use chunked upload (20 MB). */
    public static final long CHUNKED_UPLOAD_THRESHOLD = 20L * 1024 * 1024;

    // ──────────────────────────────────────────────
    // UI Throttling
    // ──────────────────────────────────────────────

    /** Minimum interval (ms) between UI progress updates to prevent main-thread floods. */
    public static final long PROGRESS_THROTTLE_MS = 300;

    // ──────────────────────────────────────────────
    // Local cache
    // ──────────────────────────────────────────────

    /** Subdirectory inside getCacheDir() where downloaded Box files are stored. */
    public static final String CACHE_SUBDIR = "box_files";

    // ──────────────────────────────────────────────
    // Request codes
    // ──────────────────────────────────────────────

    public static final int REQUEST_EDIT_FILE = 1001;
}
