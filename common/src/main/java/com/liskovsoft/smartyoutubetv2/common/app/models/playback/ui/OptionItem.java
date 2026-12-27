package com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui;

public interface OptionItem {
    int getId();
    CharSequence getTitle();
    default void setTitle(CharSequence title) {}
    CharSequence getDescription();
    default void setDescription(CharSequence description) {}
    default boolean isEnabled() { return true; }
    default void setEnabled(boolean enabled) {}
    default int getIconResId() { return 0; }
    default void setIconResId(int iconResId) {}
    default void setUpdateListener(Runnable listener) {}
    default void notifyUpdated() {}
    boolean isSelected();
    void onSelect(boolean isSelected);
    Object getData();
    void setRequired(OptionItem... items);
    OptionItem[] getRequired();
    void setRadio(OptionItem... items);
    OptionItem[] getRadio();
    ChatReceiver getChatReceiver();
    CommentsReceiver getCommentsReceiver();
}
