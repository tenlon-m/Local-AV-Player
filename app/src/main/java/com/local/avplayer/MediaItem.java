package com.local.avplayer;

/** 一个可播放的本地媒体条目 */
public class MediaItem {

    public String path = "";
    public String name = "";
    public String folder = "";
    public long size;
    public long duration;
    public long modified;
    public boolean video;

    public MediaItem() {
    }

    public MediaItem(String path, String name, long size, long duration, long modified, boolean video) {
        this.path = path;
        this.name = name;
        this.folder = FileUtils.parentOf(path);
        this.size = size;
        this.duration = duration;
        this.modified = modified;
        this.video = video;
    }

    public String subtitle() {
        StringBuilder sb = new StringBuilder();
        if (duration > 0) {
            sb.append(FileUtils.formatDuration(duration)).append("  ·  ");
        }
        sb.append(FileUtils.formatSize(size));
        sb.append("  ·  ").append(FileUtils.folderLabel(folder));
        return sb.toString();
    }
}