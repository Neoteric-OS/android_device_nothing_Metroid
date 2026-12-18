/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.constants;

/**
 * Centralized constants shared across multiple GlyphMatrixSettings source files.
 * Constants used by only one file stay private static final in that file.
 */
public final class Constants {
    private Constants() {}

    // =========================================================================
    // Settings.Secure / SharedPreferences keys (shared)
    // =========================================================================

    /** Master switch for Glyph Matrix (matches stock Settings.Global key) - Fragment, GlyphService, services, tile */
    public static final String GLYPH_MATRIX_ENABLE = "led_effect_enable";

    /** Matrix brightness (0-4095) - Fragment, GlyphService, previews */
    public static final String GLYPH_MATRIX_BRIGHTNESS = "glyph_matrix_brightness";

    /** Toy timeout duration in seconds - Fragment, GlyphService */
    public static final String GLYPH_MATRIX_TIMEOUT = "glyph_matrix_timeout";

    /** Master switch for Glyph toys (enabled by default) - Fragment, GlyphTouchButtonManager, GlyphService */
    public static final String GLYPH_TOYS_ENABLED = "glyph_toys_enabled";

    /** Selected toy - Fragment, GlyphTouchButtonManager, database helper */
    public static final String GLYPH_SELECTED_TOY = "glyph_selected_toy";

    /** Always-on toy - Fragment */
    public static final String GLYPH_ALWAYS_ON_TOY = "glyph_always_on_toy";

    /** Feature toggles - Fragment and the matching feature service */
    public static final String FLIP_TO_GLYPH = "glyph_flip_to_glyph";
    public static final String MUSIC_VISUALIZER_ENABLED = "glyph_music_visualizer_enabled";
    public static final String CALL_ANIMATIONS_ENABLED = "glyph_call_animations_enabled";
    public static final String AUTO_BRIGHTNESS_ENABLED = "glyph_auto_brightness_enabled";
    public static final String CHARGING_ENABLED = "glyph_charging_enabled";
    public static final String POWERSHARE_ENABLED = "glyph_powershare_enabled";
    public static final String VOLUME_INDICATOR_ENABLED = "glyph_volume_indicator_enabled";
    public static final String RECORDING_LED_ENABLED = "glyph_recording_led_enabled";

    /** Bedtime schedule - Fragment */
    public static final String BEDTIME_SCHEDULE = "glyph_bedtime_schedule";

    /** Notification animations toggle - NotificationsFragment, GlyphNotificationService */
    public static final String NOTIFICATION_ANIMATIONS_ENABLED = "glyph_notification_animations_enabled";
    public static final String TIMER_ENABLED = "glyph_timer_enabled";
    public static final String PROGRESS_ENABLED = "glyph_progress_enabled";

    /** Essential notifications - GlyphMatrixSettingsFragment, EssentialNotificationFragment, GlyphNotificationService */
    public static final String ESSENTIAL_NOTIFICATIONS_ENABLED = "glyph_essential_notifications_enabled";
    public static final String ESSENTIAL_NOTIFICATION_APPS = "glyph_essential_notification_apps";

    /** Essential notification icon overrides - EssentialNotificationFragment, GlyphNotificationService */
    public static final String ESSENTIAL_NOTIFICATION_ICON = "glyph_essential_notification_icon";
    public static final String ESSENTIAL_NOTIFICATION_ICON_APP_PREFIX = "glyph_essential_notification_icon_app_";
    public static final String ESSENTIAL_NOTIFICATION_CONTACT_ICONS = "glyph_essential_notification_contact_icons";
    public static final String ESSENTIAL_NOTIFICATION_CONTACTS = "glyph_essential_notification_contacts";
    public static final String ESSENTIAL_NOTIFICATION_CONTACT_ICON_PREFIX = "glyph_essential_notification_contact_icon_";

    /** Essential notification app icons screen - GlyphMatrixSettingsFragment, EssentialNotificationFragment */
    public static final String ESSENTIAL_NOTIFICATION_APP_ICONS = "glyph_essential_notification_app_icons";
    public static final String ESSENTIAL_NOTIFICATION_IMPORT_ICON = "glyph_essential_notification_import_icon";

    /** Notification icon/animation keys - NotificationsFragment, EssentialNotificationFragment, GlyphNotificationService */
    public static final String NOTIFICATION_ICON = "glyph_notification_icon";
    public static final String NOTIFICATION_ANIMATION = "glyph_notification_animation";
    public static final String NOTIFICATION_ANIMATION_APPS = "glyph_notification_animation_apps";
    public static final String NOTIFICATION_ANIMATION_EXCLUDED_APPS = "glyph_notification_animation_excluded_apps";
    public static final String NOTIFICATION_ANIMATION_APP_OVERRIDES = "glyph_notification_app_animations";
    public static final String NOTIFICATION_ANIMATION_APP_PREFIX = "glyph_notification_animation_app_";
    public static final String NOTIFICATION_ANIMATION_CONTACT_OVERRIDES = "glyph_notification_contact_animations";
    public static final String NOTIFICATION_ANIMATION_CONTACTS = "glyph_notification_animation_contacts";
    public static final String NOTIFICATION_ANIMATION_CONTACT_PREFIX = "glyph_notification_animation_contact_";

    /** Preview preference key - GlyphMatrixSettingsFragment, CallsFragment, NotificationsFragment, EssentialNotificationFragment */
    public static final String PREF_GLYPH_PREVIEW = "pref_glyph_preview";

    /** Per-SIM and per-contact call animation keys and per-import display name keys. */
    public static final String CALL_ANIMATION_SUB_PREFIX = "glyph_call_animation_sub_";
    public static final String CALL_ANIMATION_NAME_PREFIX = "glyph_call_animation_name_";
    public static final String CALL_ANIMATION_CONTACT_OVERRIDES = "glyph_call_contact_animations";
    public static final String CALL_ANIMATION_CONTACTS = "glyph_call_animation_contacts";
    public static final String CALL_ANIMATION_CONTACT_PREFIX = "glyph_call_animation_contact_";

    /** Cached contact display name fallback keyed by ContactsContract.Contacts.LOOKUP_KEY. */
    public static final String CONTACT_DISPLAY_NAME_PREFIX = "glyph_contact_display_name_";

    /** Preference keys used by GlyphMatrixSettingsFragment (not shared outside fragment) */
    public static final String KEY_GLYPH_MATRIX_MAIN_SWITCH = "glyph_matrix_main_switch";
    public static final String KEY_GLYPH_MATRIX_BRIGHTNESS = "glyph_matrix_brightness";
    public static final String KEY_GLYPH_TOYS_TIMEOUT = "glyph_toys_timeout";
    public static final String KEY_CATEGORY_CALLS = "category_calls";

    /** Animation import preference key - GlyphMatrixSettingsFragment */
    public static final String KEY_ANIM_IMPORT = "glyph_anim_import";

    // Toy settings used by the database helper and provider
    public static final String TOY_COMPONENT_ORDER = "glyph_toy_component_order";
    public static final String TOY_AOD_COMPONENT = "glyph_aod_toy_component";
    public static final String TOY_ACTIVE_PREFIX = "glyph_toy_active_";

    // =========================================================================
    // Intent Actions
    // =========================================================================

    public static final String ACTION_GLYPH_TOY = "com.nothing.glyph.TOY";
    public static final String ACTION_TOY_CHANGED = "com.nothing.thirdparty.ACTION_TOY_CHANGED";
    public static final String ACTION_NOTHING_TOUCH_EVENT = "nothing.touch.event";
    public static final String ACTION_GLYPH_TOUCH_BUTTON = "com.nothing.thirdparty.ACTION_GLYPH_TOUCH_BUTTON";
    public static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    /** Subscription-scoped phone state broadcast carrying subId and incoming number. */
    public static final String ACTION_SUBSCRIPTION_PHONE_STATE_CHANGED =
            "android.intent.action.SUBSCRIPTION_PHONE_STATE";
    /** Glyph torch QS tile -> GlyphService */
    public static final String ACTION_SET_GLYPH_TORCH = "com.nothing.thirdparty.SET_GLYPH_TORCH";
    /** BootReceiver -> GlyphService to ensure configured Always-On toy starts after boot */
    public static final String ACTION_SYNC_ALWAYS_ON_TOY = "com.nothing.thirdparty.SYNC_ALWAYS_ON_TOY";

    // =========================================================================
    // Intent Extras / Touch Events
    // =========================================================================

    public static final String EXTRA_GLYPH_TORCH_ACTIVE = "glyph_torch_active";
    public static final String EXTRA_SCREEN = "screen";
    public static final String EXTRA_CALL_SUB_ID = "call_sub_id";
    public static final String EXTRA_CALL_SIM_SLOT = "call_sim_slot";
    public static final String EXTRA_CALL_CARRIER = "call_carrier";
    public static final String EXTRA_ESSENTIAL_PACKAGE = "essential_package";
    public static final String EXTRA_ESSENTIAL_APP_NAME = "essential_app_name";
    public static final String EXTRA_NOTIFICATION_PACKAGE = "notification_package";
    public static final String EXTRA_NOTIFICATION_APP_NAME = "notification_app_name";
    public static final String EXTRA_CONTACT_LOOKUP_KEY = "contact_lookup_key";
    public static final String EXTRA_CONTACT_NAME = "contact_name";

    /** GlyphTouchButtonManager <-> toy services */
    public static final int KEYCODE_AW9380X = 251;
    public static final int MSG_GLYPH_TOY = 1;
    public static final String MSG_GLYPH_TOY_DATA = "data";
    public static final String EVENT_CHANGE = "change";
    public static final String EVENT_LONG_PRESS = "long_press";
    public static final String EVENT_AOD = "aod";
    public static final String EVENT_ACTION_DOWN = "action_down";
    public static final String EVENT_ACTION_UP = "action_up";

    // =========================================================================
    // Calls / Notifications screens
    // =========================================================================

    public static final String SCREEN_NOTIFICATIONS = "notifications";
    public static final String SCREEN_ESSENTIAL_APP_ICONS = "essential_app_icons";
    public static final String SCREEN_ESSENTIAL_APP_ICON_PICKER = "essential_app_icon_picker";
    public static final String SCREEN_ESSENTIAL_CONTACT_ICONS = "essential_contact_icons";
    public static final String SCREEN_ESSENTIAL_CONTACT_ICON_PICKER = "essential_contact_icon_picker";
    public static final String SCREEN_NOTIFICATION_APPS = "notification_apps";
    public static final String SCREEN_NOTIFICATION_APP_ANIMATIONS = "notification_app_animations";
    public static final String SCREEN_NOTIFICATION_APP_ANIMATION_PICKER = "notification_app_animation_picker";
    public static final String SCREEN_CONTACT_NOTIFICATION_ANIMATIONS = "contact_notification_animations";
    public static final String SCREEN_CONTACT_NOTIFICATION_ANIMATION_PICKER = "contact_notification_animation_picker";
    public static final String SCREEN_CONTACT_CALL_ANIMATIONS = "contact_call_animations";
    public static final String SCREEN_CONTACT_CALL_ANIMATION_PICKER = "contact_call_animation_picker";
    public static final String SCREEN_ESSENTIAL_APPS = "essential_apps";

    // =========================================================================
    // Toy metadata keys
    // =========================================================================

    public static final String META_TOY_NAME = "com.nothing.glyph.toy.name";
    public static final String META_TOY_IMAGE = "com.nothing.glyph.toy.image";
    public static final String META_TOY_SUMMARY = "com.nothing.glyph.toy.summary";
    public static final String META_TOY_LONGPRESS = "com.nothing.glyph.toy.longpress";
    public static final String META_TOY_AOD_SUPPORT = "com.nothing.glyph.toy.aod_support";
    public static final String META_TOY_INTRODUCTION = "com.nothing.glyph.toy.introduction";

    // =========================================================================
    // Resource name prefixes (dynamic discovery)
    // =========================================================================

    public static final String PREFIX_NOTIF_ICON = "notif_icon_";
    public static final String PREFIX_NOTIF = "notif_";
    public static final String PREFIX_RING = "ring_";
    public static final String PREFIX_CUSTOM_ICON = "custom_icon:";
    public static final String DIR_CUSTOM_ICONS = "essential_notification_icons";
    public static final String PREFIX_CUSTOM_ICON_NAME = "glyph_essential_notification_custom_icon_name_";

    // =========================================================================
    // Resource names (toys & animations)
    // =========================================================================

    public static final String RAW_FINGER_GUESS = "finger_guess";
    public static final String RAW_BOTTLE_NO_BG = "bottle_no_bg";
    public static final String RAW_BOTTLE_HAS_BG = "bottle_has_bg";
    public static final String RAW_SOLAR_POSITIONS = "solar_positions";

    /** Toy animation names shared by IconResourceLoader and the toy services */
    public static final String[] TOY_ANIMATION_NAMES = {
        RAW_FINGER_GUESS, RAW_BOTTLE_NO_BG, RAW_BOTTLE_HAS_BG, RAW_SOLAR_POSITIONS
    };

    public static final String DRAWABLE_IC_ROCK = "ic_rock";
    public static final String DRAWABLE_IC_SCISSORS = "ic_scissors";
    public static final String DRAWABLE_IC_PAPER = "ic_paper";
    public static final String DRAWABLE_IC_CALL_ANSWER = "ic_call_answer";
    public static final String DRAWABLE_IC_CALL_ANSWER_LOW = "ic_call_answer_low";
    public static final String DRAWABLE_IC_BATTERY_SKULL_0 = "ic_battery_skull_0";
    public static final String DRAWABLE_IC_BATTERY_SKULL_1 = "ic_battery_skull_1";
    public static final String DRAWABLE_IC_BATTERY_SKULL_2 = "ic_battery_skull_2";

    /** Animation style names - GlyphCallService, CallsFragment */
    public static final String ANIM_STYLE_STOCK = "stock";
    public static final String ANIM_STYLE_WAVE = "wave";
    public static final String ANIM_STYLE_PULSE = "pulse";
    /** Prefix for a specific imported composer animation: composer:file-name. */
    public static final String ANIM_STYLE_COMPOSER_PREFIX = "composer:";

    /** Notification icon styles - NotificationsFragment, EssentialNotificationFragment, GlyphNotificationService */
    public static final String NOTIFICATION_ICON_MESSAGE = "message";
    public static final String NOTIFICATION_ICON_DOT = "dot";

    /** Default values */
    public static final String DEFAULT_NOTIFICATION_ICON = "app";
    public static final String DEFAULT_NOTIFICATION_ANIMATION = "stock";
    public static final String DEFAULT_CALL_ANIMATION_STYLE = "pulse";

    // =========================================================================
    // Shared animation storage (used for both calls and notifications)
    // =========================================================================

    public static final String DIR_ANIMATIONS = "glyph_animations";
    public static final String ANIMATION_FILE_PREFIX = "glyph_animation_";
    public static final String ANIMATION_FILE_EXT = ".bin";
    public static final String ANIMATION_NAME_PREFIX = "glyph_animation_name_";
    public static final String ANIMATION_NAMESPACE_PREFIX = "glyph_animation_ns_";

    // =========================================================================
    // Content provider / database
    // =========================================================================

    public static final String AUTHORITY = "com.nothing.glyphtoyprovider";
    public static final String CONTENT_URI_ROOT = "content://com.nothing.glyphtoyprovider";
    public static final String CONTENT_URI_TOY = "content://com.nothing.glyphtoyprovider/glyph_toy";
    public static final String CONTENT_URI_ACTIVE_AOD = "content://com.nothing.glyphtoyprovider/active_aod_toy_name";

    public static final String TABLE_GLYPH_TOY = "glyph_toy";
    public static final String COL_ID = "_id";
    public static final String COL_TOY_ORDER = "toy_order";
    public static final String COL_PACKAGE_NAME = "package_name";
    public static final String COL_SERVICE_NAME = "service_name";
    public static final String COL_PREVIEW_RES_ID = "preview_res_id";
    public static final String COL_TOY_NAME_RES_ID = "toy_name_res_id";
    public static final String COL_IS_ACTIVE = "is_active";
    public static final String COL_SUMMARY = "summary";
    public static final String COL_INTRODUCTION = "introduction";
    public static final String COL_IS_AOD = "is_aod";
    public static final String COL_IS_AOD_ACTIVE = "is_aod_active";
    public static final String COL_HAS_LONGPRESS = "has_longpress";

    // =========================================================================
    // Sysfs / device paths
    // =========================================================================

    public static final String SYSFS_POWER = "/sys/class/leds/matrix-leds/led_power_on";
    public static final String SYSFS_LIGHT_ID_INFO = "/sys/class/leds/matrix-leds/light_id_info";
    public static final String SYSFS_FRAME_BRIGHTNESS = "/sys/class/leds/matrix-leds/frame_brightness";
    public static final String SYSFS_RED_BRIGHTNESS = "/sys/class/leds/red/brightness";
    public static final String SYSFS_REVERSE_STATUS = "/sys/class/qcom-battery/wls_reverse_status";

    // =========================================================================
    // Matrix constants
    // =========================================================================

    public static final int MATRIX_GRID_SIZE = 25;
    public static final int MATRIX_TOTAL_CHANNELS = 625;
    public static final int CELLS = MATRIX_TOTAL_CHANNELS;
    public static final int MATRIX_PHYSICAL_LEDS = 489;
    public static final int MAX_BRIGHTNESS_4095 = 4095;
    public static final int MAX_BRIGHTNESS_2047 = 2047;

    /** Light IDs used by the Glyph Matrix HAL */
    public static final int LIGHT_ID_VOICE = 105;
    public static final int LIGHT_ID_MATRIX = 121;
    public static final int LIGHT_ID_MATRIX_ALT = 115;
    public static final int LIGHT_ID_APP_MATRIX = 123;

    /** Always-on toys are rendered at a subdued level while the display is off. */
    public static final int AOD_BRIGHTNESS_DIVISOR = 4;

    /** Row offsets for the 25x25 grid -> circular 489 LED mapping. */
    public static final int[] ROW_OFFSETS = {
        9, 7, 5, 4, 3, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 4, 5, 7, 9
    };

    /** Battery body row widths used by charging and battery toys. */
    public static final int[] BATTERY_ROW_WIDTHS = {
        7, 11, 15, 17, 19, 21, 21, 23, 23, 25, 25, 25, 25, 25, 25, 25,
        23, 23, 21, 21, 19, 17, 15, 11, 7
    };

    // =========================================================================
    // Animation delays
    // =========================================================================

    public static final long BATTERY_PERCENT_HOLD_MS = 2500L;
    public static final long TOY_TIMEOUT_DEFAULT_MS = 120_000L;
    public static final long LONG_PRESS_TIMEOUT_MS = 500L;
    public static final int VOLUME_ANIMATION_DELAY_MS = 32;
    public static final int VOLUME_CLEAR_DELAY_MS = 2500;
    public static final int CALL_ANIMATION_DELAY_RING = 40;
    public static final int CALL_ANIMATION_DELAY_PULSE = 80;
    public static final int POWER_SHARE_POLL_DELAY_MS = 500;
    public static final int POWER_SHARE_ANIMATION_DELAY_MS = 120;
}
