package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.content.Context;
import com.liskovsoft.appupdatechecker2.AppUpdateChecker;
import com.liskovsoft.sharedutils.helpers.AppInfoHelpers;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.locale.LocaleUtility;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.ATVBridgePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.AmazonBridgePresenter;
import android.app.Activity;
import androidx.appcompat.app.AlertDialog;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.AppUpdatePresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxApkVariant;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxApkVariantResolver;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxPreferredVariant;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannel;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager;
import com.liskovsoft.smartyoutubetv2.common.vox.ota.hud.VoxOtaHudPresenter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

public class AboutSettingsPresenter extends BasePresenter<Void> {
    private final AppUpdateChecker mUpdateChecker;

    public AboutSettingsPresenter(Context context) {
        super(context);

        mUpdateChecker = new AppUpdateChecker(getContext(), null);
    }

    public static AboutSettingsPresenter instance(Context context) {
        return new AboutSettingsPresenter(context);
    }

    public void show() {
        String mainTitle = String.format("%s %s",
                getContext().getString(R.string.app_name),
                AppInfoHelpers.getAppVersionName(getContext()));

        AppDialogPresenter settingsPresenter = AppDialogPresenter.instance(getContext());

        String country = LocaleUtility.getCurrentLocale(getContext()).getCountry();

        appendUpdateCheckButton(settingsPresenter);

        appendUpdateChannelSelector(settingsPresenter);

        appendAbiSelector(settingsPresenter);

        appendAutoUpdateSwitch(settingsPresenter);

        appendUpdateChangelogButton(settingsPresenter);

        appendAboutDescription(settingsPresenter);

        appendUpdateSource(settingsPresenter);

        appendInstallBridge(settingsPresenter);

        if (!Helpers.equalsAny(country, "RU", "UA")) {
            appendDonation(settingsPresenter);
            appendFeedback(settingsPresenter);
            appendLinks(settingsPresenter);
        }

        settingsPresenter.showDialog(mainTitle);
        maybeShowAbiMigrationNotice();
    }

    private void appendAboutDescription(AppDialogPresenter settingsPresenter) {
        String desc = getContext().getString(R.string.about_vot_desc);
        if (desc == null || desc.isEmpty()) {
            return;
        }

        String title = getContext().getString(R.string.about_vot_title);
        String url = getContext().getString(R.string.about_vot_url);

        OptionItem aboutOption = UiOptionItem.from(
                title,
                desc,
                url != null && !url.isEmpty() ?
                        option -> Utils.openLink(getContext(), Utils.toQrCodeLink(url)) : null
        );

        settingsPresenter.appendSingleButton(aboutOption);
    }

    private void appendAutoUpdateSwitch(AppDialogPresenter settingsPresenter) {
        GeneralData generalData = GeneralData.instance(getContext());
        List<OptionItem> items = new ArrayList<>();

        items.add(UiOptionItem.from(getContext().getString(R.string.option_disabled),
                optionItem -> mUpdateChecker.setUpdateCheckEnabled(false),
                !mUpdateChecker.isUpdateCheckEnabled()));

        items.add(UiOptionItem.from(getContext().getString(R.string.sidebar_notification), optionItem -> {
            mUpdateChecker.setUpdateCheckEnabled(true);
            generalData.setOldUpdateNotificationsEnabled(false);
        }, mUpdateChecker.isUpdateCheckEnabled() && !generalData.isOldUpdateNotificationsEnabled()));
        
        items.add(UiOptionItem.from(getContext().getString(R.string.dialog_notification), optionItem -> {
            mUpdateChecker.setUpdateCheckEnabled(true);
            generalData.setOldUpdateNotificationsEnabled(true);
        }, mUpdateChecker.isUpdateCheckEnabled() && generalData.isOldUpdateNotificationsEnabled()));

        settingsPresenter.appendRadioCategory(getContext().getString(R.string.check_updates_auto), items);
    }

    private void appendUpdateCheckButton(AppDialogPresenter settingsPresenter) {
        OptionItem updateCheckOption = UiOptionItem.from(
                getContext().getString(R.string.check_for_updates),
                option -> {
                    if (VoxOtaHudPresenter.hasMinimizedProgress()) {
                        VoxOtaHudPresenter.restoreFromMiniHud(getContext());
                    } else {
                        AppUpdatePresenter.instance(getContext()).start(true);
                    }
                });

        settingsPresenter.appendSingleButton(updateCheckOption);
    }

    private void appendUpdateChangelogButton(AppDialogPresenter settingsPresenter) {
        List<String> changes = GeneralData.instance(getContext()).getChangelog();

        if (changes == null || changes.isEmpty()) {
            return;
        }

        List<OptionItem> changelog = new ArrayList<>();

        for (String change : changes) {
            changelog.add(UiOptionItem.from(change));
        }

        String title = String.format("%s %s",
                getContext().getString(R.string.update_changelog),
                AppInfoHelpers.getAppVersionName(getContext()));

        settingsPresenter.appendStringsCategory(title, changelog);
    }

    private void appendLinks(AppDialogPresenter settingsPresenter) {
        OptionItem releasesOption = UiOptionItem.from(getContext().getString(R.string.releases),
                option -> Utils.openLink(getContext(), Utils.toQrCodeLink(getContext().getString(R.string.releases_url))));

        OptionItem sourcesOption = UiOptionItem.from(getContext().getString(R.string.sources),
                option -> Utils.openLink(getContext(), Utils.toQrCodeLink(getContext().getString(R.string.sources_url))));

        //OptionItem webSiteOption = UiOptionItem.from(getContext().getString(R.string.web_site),
        //        option -> Utils.openLink(getContext(), Utils.toQrCodeLink(getContext().getString(R.string.web_site_url))));

        settingsPresenter.appendSingleButton(releasesOption);
        settingsPresenter.appendSingleButton(sourcesOption);
        //settingsPresenter.appendSingleButton(webSiteOption);
    }

    private void appendDonation(AppDialogPresenter settingsPresenter) {
        List<OptionItem> donateOptions = new ArrayList<>();

        Map<String, String> donations = Helpers.getMap(getContext(), R.array.donations);

        for (Entry<String, String> entry : donations.entrySet()) {
            donateOptions.add(UiOptionItem.from(
                    entry.getKey(),
                    option -> Utils.openLink(getContext(), Utils.toQrCodeLink(entry.getValue()))));
        }

        if (!donateOptions.isEmpty()) {
            settingsPresenter.appendStringsCategory(getContext().getString(R.string.donation), donateOptions);
        }
    }

    private void appendUpdateSource(AppDialogPresenter settingsPresenter) {
        List<OptionItem> options = new ArrayList<>();

        String[] updateUrls = getContext().getResources().getStringArray(R.array.update_urls);

        if (updateUrls.length <= 1) {
            return;
        }

        if (mUpdateChecker.getPreferredHost() == null) {
            mUpdateChecker.setPreferredHost(Helpers.getHost(updateUrls[0]));
        }

        for (String url : updateUrls) {
            String hostName = Helpers.getHost(url);
            options.add(UiOptionItem.from(hostName,
                    optionItem -> mUpdateChecker.setPreferredHost(hostName),
                    Helpers.equals(hostName, mUpdateChecker.getPreferredHost())));
        }

        settingsPresenter.appendRadioCategory(getContext().getString(R.string.preferred_update_source), options);
    }

    private void appendFeedback(AppDialogPresenter settingsPresenter) {
        List<OptionItem> feedbackOptions = new ArrayList<>();

        Map<String, String> feedback = Helpers.getMap(getContext(), R.array.feedback);

        for (Entry<String, String> entry : feedback.entrySet()) {
            feedbackOptions.add(UiOptionItem.from(
                    entry.getKey(),
                    option -> Utils.openLink(getContext(), Utils.toQrCodeLink(entry.getValue()))));
        }

        if (!feedbackOptions.isEmpty()) {
            settingsPresenter.appendStringsCategory(getContext().getString(R.string.feedback), feedbackOptions);
        }
    }

    private void appendInstallBridge(AppDialogPresenter settingsPresenter) {
        OptionItem installBridgeOption = UiOptionItem.from(
                getContext().getString(R.string.install_bridge),
                option -> startBridgePresenter());

        settingsPresenter.appendSingleButton(installBridgeOption);
    }

    private void appendUpdateChannelSelector(AppDialogPresenter settingsPresenter) {
        VoxUpdateChannelManager channelManager = VoxUpdateChannelManager.instance(getContext());
        VoxUpdateChannel currentChannel = channelManager.getUpdateChannel();

        List<OptionItem> channelOptions = new ArrayList<>();

        // 1. Стабильный канал
        channelOptions.add(UiOptionItem.from(
                getContext().getString(R.string.vox_update_channel_stable),
                getContext().getString(R.string.vox_update_channel_stable_desc),
                optionItem -> {
                    if (currentChannel != VoxUpdateChannel.STABLE) {
                        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE);
                        showReturnToStableDialog(channelManager, settingsPresenter);
                    }
                },
                currentChannel == VoxUpdateChannel.STABLE
        ));

        // 2. Тестовый (Beta) канал
        channelOptions.add(UiOptionItem.from(
                getContext().getString(R.string.vox_update_channel_test),
                getContext().getString(R.string.vox_update_channel_test_desc),
                optionItem -> {
                    if (currentChannel != VoxUpdateChannel.TEST) {
                        showTestChannelConsentDialog(channelManager, settingsPresenter);
                    }
                },
                currentChannel == VoxUpdateChannel.TEST
        ));

        settingsPresenter.appendRadioCategory(getContext().getString(R.string.vox_update_channel), channelOptions);
    }

    private void appendAbiSelector(AppDialogPresenter settingsPresenter) {
        VoxUpdateChannelManager channelManager = VoxUpdateChannelManager.instance(getContext());
        VoxPreferredVariant currentPref = channelManager.getPreferredApkVariant();
        List<String> supportedAbis = VoxApkVariantResolver.resolveSupportedAbis();

        List<OptionItem> abiOptions = new ArrayList<>();

        abiOptions.add(UiOptionItem.from(
                getContext().getString(R.string.vox_abi_auto_keep),
                getContext().getString(R.string.vox_abi_auto_keep_desc),
                optionItem -> channelManager.setPreferredApkVariant(VoxPreferredVariant.AUTO_KEEP),
                currentPref == VoxPreferredVariant.AUTO_KEEP
        ));

        addAbiOption(abiOptions, channelManager, currentPref, supportedAbis,
                VoxPreferredVariant.UNIVERSAL, R.string.vox_abi_universal);
        addAbiOption(abiOptions, channelManager, currentPref, supportedAbis,
                VoxPreferredVariant.ARM64_V8A, R.string.vox_abi_arm64);
        addAbiOption(abiOptions, channelManager, currentPref, supportedAbis,
                VoxPreferredVariant.ARMEABI_V7A, R.string.vox_abi_armeabi);
        addAbiOption(abiOptions, channelManager, currentPref, supportedAbis,
                VoxPreferredVariant.X86, R.string.vox_abi_x86);

        settingsPresenter.appendRadioCategory(getContext().getString(R.string.vox_abi_selector_title), abiOptions);
    }

    private void addAbiOption(
            List<OptionItem> options,
            VoxUpdateChannelManager channelManager,
            VoxPreferredVariant currentPref,
            List<String> supportedAbis,
            VoxPreferredVariant optionVariant,
            int labelResId
    ) {
        boolean compatible = optionVariant.toApkVariant().isCompatibleWith(supportedAbis);
        if (!compatible) {
            return;
        }
        String label = getContext().getString(labelResId);
        options.add(UiOptionItem.from(
                label,
                optionItem -> channelManager.setPreferredApkVariant(optionVariant),
                currentPref == optionVariant
        ));
    }

    private void maybeShowAbiMigrationNotice() {
        VoxUpdateChannelManager channelManager = VoxUpdateChannelManager.instance(getContext());
        if (!channelManager.shouldShowAbiMigrationNotice()) {
            return;
        }
        VoxApkVariant deviceVariant = VoxApkVariantResolver.resolveDevicePrimaryVariant();
        if (deviceVariant == null) {
            return;
        }
        Context context = getContext();
        if (!(context instanceof Activity) || !Utils.checkActivity((Activity) context)) {
            return;
        }
        Activity activity = (Activity) context;
        try {
            new AlertDialog.Builder(activity, R.style.AppDialog)
                    .setTitle(R.string.vox_abi_migration_title)
                    .setMessage(activity.getString(R.string.vox_abi_migration_message, deviceVariant.getDisplayName()))
                    .setPositiveButton(
                            activity.getString(R.string.vox_abi_migration_switch_btn, deviceVariant.getDisplayName()),
                            (dialog, which) -> channelManager.setPreferredApkVariant(VoxPreferredVariant.fromId(deviceVariant.getId()))
                    )
                    .setNegativeButton(R.string.vox_abi_migration_keep_btn, null)
                    .show();
            channelManager.setSeenAbiMigrationNotice(true);
        } catch (Throwable ignored) {
        }
    }

    private void showTestChannelConsentDialog(VoxUpdateChannelManager channelManager, AppDialogPresenter settingsPresenter) {
        Context context = getContext();
        if (!(context instanceof Activity) || !Utils.checkActivity((Activity) context)) {
            channelManager.setUpdateChannel(VoxUpdateChannel.TEST);
            show();
            return;
        }

        Activity activity = (Activity) context;
        boolean[] optInDiag = new boolean[]{false}; // Default OFF

        String[] choices = new String[]{activity.getString(R.string.vox_update_channel_test_opt_in_diag)};
        boolean[] checkedItems = new boolean[]{false};

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, R.style.AppDialog);
        builder.setTitle(R.string.vox_update_channel_test_warning_title)
                .setMessage(R.string.vox_update_channel_test_warning_message)
                .setMultiChoiceItems(choices, checkedItems, (dialog, which, isChecked) -> {
                    optInDiag[0] = isChecked;
                })
                .setPositiveButton(R.string.vox_update_channel_test_enable_btn, (dialog, which) -> {
                    dialog.dismiss();
                    channelManager.setUpdateChannel(VoxUpdateChannel.TEST);
                    channelManager.setBetaDiagnosticsEnabled(optInDiag[0]);
                    channelManager.setSeenTestChannelWarning(true);
                    settingsPresenter.closeDialog();
                    show();
                })
                .setNegativeButton(R.string.cancel_dialog, (dialog, which) -> {
                    dialog.dismiss();
                    show();
                })
                .setCancelable(true);

        try {
            builder.create().show();
        } catch (Exception e) {
            channelManager.setUpdateChannel(VoxUpdateChannel.TEST);
            show();
        }
    }

    private void showReturnToStableDialog(VoxUpdateChannelManager channelManager, AppDialogPresenter settingsPresenter) {
        Context context = getContext();
        if (!(context instanceof Activity) || !Utils.checkActivity((Activity) context)) {
            show();
            return;
        }

        Activity activity = (Activity) context;
        boolean[] optInDiag = new boolean[]{false}; // Default OFF

        String[] choices = new String[]{activity.getString(R.string.vox_update_channel_stable_opt_in_diag)};
        boolean[] checkedItems = new boolean[]{false};

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, R.style.AppDialog);
        builder.setTitle(R.string.vox_update_channel_stable_switch_title)
                .setMessage(R.string.vox_update_channel_stable_switch_message)
                .setMultiChoiceItems(choices, checkedItems, (dialog, which, isChecked) -> {
                    optInDiag[0] = isChecked;
                })
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    dialog.dismiss();
                    channelManager.setStableDiagnosticsEnabled(optInDiag[0]);
                    settingsPresenter.closeDialog();
                    show();
                })
                .setCancelable(true);

        try {
            builder.create().show();
        } catch (Exception e) {
            show();
        }
    }

    private void startBridgePresenter() {
        MessageHelpers.showLongMessage(getContext(), R.string.enable_voice_search_desc);

        ATVBridgePresenter atvPresenter = ATVBridgePresenter.instance(getContext());
        atvPresenter.runBridgeInstaller(true);
        atvPresenter.unhold();

        AmazonBridgePresenter amazonPresenter = AmazonBridgePresenter.instance(getContext());
        amazonPresenter.runBridgeInstaller(true);
        amazonPresenter.unhold();
    }
}
