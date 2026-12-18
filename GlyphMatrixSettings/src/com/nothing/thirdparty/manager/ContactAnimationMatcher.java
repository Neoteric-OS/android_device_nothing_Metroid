/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.manager;

import android.app.Notification;
import android.app.Person;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.provider.ContactsContract;
import android.service.notification.StatusBarNotification;
import android.telephony.PhoneNumberUtils;
import android.text.TextUtils;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Maintains an asynchronously refreshed in-memory index of contacts with custom
 * Glyph Matrix call or notification animations, enabling fast non-blocking matching
 * for incoming calls and notifications.
 */
public final class ContactAnimationMatcher {
    private static final String TAG = "ContactAnimMatcher";

    /** Basic info resolved when picking a contact from ContactsProvider. */
    public static final class PickedContact {
        public final String lookupKey;
        public final String displayName;

        public PickedContact(String lookupKey, String displayName) {
            this.lookupKey = lookupKey;
            this.displayName = displayName;
        }
    }

    /** UI row info resolved for a stored contact lookup key. */
    public static final class ContactDisplayInfo {
        public final String lookupKey;
        public final String displayName;
        public final Drawable avatar;

        public ContactDisplayInfo(String lookupKey, String displayName, Drawable avatar) {
            this.lookupKey = lookupKey;
            this.displayName = displayName;
            this.avatar = avatar;
        }
    }

    /** Cached matching metadata for one configured contact. */
    private static final class ContactRecord {
        final String storedLookupKey;
        final String currentLookupKey;
        final long contactId;
        final String normalizedName;
        final Set<String> lookupKeys;
        final List<String> phoneNumbers;
        final Set<String> emails;
        final String callAnimation;
        final String notificationAnimation;
        final String essentialIcon;

        ContactRecord(String storedLookupKey, String currentLookupKey, long contactId,
                String normalizedName, Set<String> lookupKeys, List<String> phoneNumbers,
                Set<String> emails, String callAnimation, String notificationAnimation,
                String essentialIcon) {
            this.storedLookupKey = storedLookupKey;
            this.currentLookupKey = currentLookupKey;
            this.contactId = contactId;
            this.normalizedName = normalizedName;
            this.lookupKeys = lookupKeys;
            this.phoneNumbers = phoneNumbers;
            this.emails = emails;
            this.callAnimation = callAnimation;
            this.notificationAnimation = notificationAnimation;
            this.essentialIcon = essentialIcon;
        }

        boolean matchesLookupKey(String candidate) {
            if (TextUtils.isEmpty(candidate)) return false;
            if (candidate.equals(storedLookupKey) || candidate.equals(currentLookupKey)) {
                return true;
            }
            if (lookupKeys.contains(candidate)) return true;
            if (candidate.indexOf('.') >= 0) {
                for (String part : candidate.split("\\.")) {
                    if (!part.isEmpty() && lookupKeys.contains(part)) return true;
                }
            }
            return false;
        }
    }

    private interface RecordValueExtractor {
        String extract(ContactRecord record);
    }

    private static final RecordValueExtractor EXTRACT_NOTIF_ANIMATION =
            record -> record.notificationAnimation;
    private static final RecordValueExtractor EXTRACT_ESSENTIAL_ICON =
            record -> record.essentialIcon;

    private final Context mContext;
    private final SharedPreferences mPrefs;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private ExecutorService mExecutor;
    private ContentObserver mContactsObserver;
    private Runnable mOnCacheUpdated;
    private boolean mStarted;
    private volatile List<ContactRecord> mRecords = Collections.emptyList();
    private volatile boolean mCacheLoaded;

    // Strong reference required because SharedPreferences stores listeners weakly.
    private final SharedPreferences.OnSharedPreferenceChangeListener mPrefListener =
            (prefs, key) -> {
                if (key == null || isRelevantPrefKey(key)) {
                    scheduleRefresh();
                }
            };

    public ContactAnimationMatcher(Context context) {
        mContext = context.getApplicationContext();
        mPrefs = PreferenceManager.getDefaultSharedPreferences(mContext);
    }

    public void start() {
        if (mStarted) return;
        mStarted = true;
        mExecutor = Executors.newSingleThreadExecutor();
        mPrefs.registerOnSharedPreferenceChangeListener(mPrefListener);
        mContactsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                scheduleRefresh();
            }
        };
        try {
            mContext.getContentResolver().registerContentObserver(
                    ContactsContract.Contacts.CONTENT_URI, true, mContactsObserver);
        } catch (SecurityException e) {
            Log.w(TAG, "Cannot observe contacts changes", e);
        }
        scheduleRefresh();
    }

    public void stop() {
        if (!mStarted) return;
        mStarted = false;
        mPrefs.unregisterOnSharedPreferenceChangeListener(mPrefListener);
        if (mContactsObserver != null) {
            try {
                mContext.getContentResolver().unregisterContentObserver(mContactsObserver);
            } catch (Exception ignored) {}
            mContactsObserver = null;
        }
        if (mExecutor != null) {
            mExecutor.shutdownNow();
            mExecutor = null;
        }
        mRecords = Collections.emptyList();
        mCacheLoaded = false;
    }

    public void setOnCacheUpdatedListener(Runnable listener) {
        mOnCacheUpdated = listener;
    }

    public boolean isCacheLoaded() {
        return mCacheLoaded;
    }

    public void scheduleRefresh() {
        ExecutorService executor = mExecutor;
        if (!mStarted || executor == null || executor.isShutdown()) return;
        executor.execute(this::rebuildCache);
    }

    private static boolean isRelevantPrefKey(String key) {
        return Constants.CALL_ANIMATION_CONTACTS.equals(key)
                || Constants.NOTIFICATION_ANIMATION_CONTACTS.equals(key)
                || Constants.ESSENTIAL_NOTIFICATION_CONTACTS.equals(key)
                || key.startsWith(Constants.CALL_ANIMATION_CONTACT_PREFIX)
                || key.startsWith(Constants.NOTIFICATION_ANIMATION_CONTACT_PREFIX)
                || key.startsWith(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICON_PREFIX)
                || key.startsWith(Constants.CONTACT_DISPLAY_NAME_PREFIX);
    }

    private void rebuildCache() {
        Set<String> allContacts = AnimationOverridesStore.getAllOverrideContacts(mPrefs);
        if (allContacts.isEmpty()) {
            mRecords = Collections.emptyList();
            mCacheLoaded = true;
            notifyCacheUpdated();
            return;
        }
        List<ContactRecord> built = new ArrayList<>(allContacts.size());
        for (String lookupKey : allContacts) {
            String callAnim = AnimationOverridesStore.getContactCallAnimation(mPrefs, lookupKey);
            String notifAnim = AnimationOverridesStore.getContactNotificationAnimation(
                    mPrefs, lookupKey);
            String essentialIcon = AnimationOverridesStore.getContactEssentialIcon(
                    mPrefs, lookupKey);
            if (TextUtils.isEmpty(callAnim) && TextUtils.isEmpty(notifAnim)
                    && TextUtils.isEmpty(essentialIcon)) {
                continue;
            }
            built.add(loadContactRecord(lookupKey, callAnim, notifAnim, essentialIcon));
        }
        mRecords = Collections.unmodifiableList(built);
        mCacheLoaded = true;
        notifyCacheUpdated();
    }

    private void notifyCacheUpdated() {
        Runnable listener = mOnCacheUpdated;
        if (listener != null && mStarted) {
            mHandler.post(listener);
        }
    }

    private ContactRecord loadContactRecord(String storedLookupKey, String callAnim,
            String notifAnim, String essentialIcon) {
        String currentLookupKey = storedLookupKey;
        long contactId = -1L;
        String displayName = AnimationOverridesStore.getStoredContactName(mPrefs, storedLookupKey);
        List<String> phones = new ArrayList<>();
        Set<String> emails = new HashSet<>();

        try {
            ContentResolver cr = mContext.getContentResolver();
            Uri contactUri = resolveContactUri(cr, storedLookupKey);
            if (contactUri != null) {
                try (Cursor cursor = cr.query(contactUri,
                        new String[]{
                                ContactsContract.Contacts._ID,
                                ContactsContract.Contacts.LOOKUP_KEY,
                                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
                        }, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        contactId = cursor.getLong(0);
                        String resolvedKey = cursor.getString(1);
                        if (!TextUtils.isEmpty(resolvedKey)) currentLookupKey = resolvedKey;
                        String resolvedName = cursor.getString(2);
                        if (!TextUtils.isEmpty(resolvedName)) displayName = resolvedName;
                    }
                }
            }
            if (contactId >= 0) {
                try (Cursor pc = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " = ?",
                        new String[]{String.valueOf(contactId)}, null)) {
                    if (pc != null) {
                        while (pc.moveToNext()) {
                            String number = pc.getString(0);
                            if (!TextUtils.isEmpty(number)) phones.add(number);
                        }
                    }
                }
                try (Cursor ec = cr.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                        new String[]{ContactsContract.CommonDataKinds.Email.ADDRESS},
                        ContactsContract.CommonDataKinds.Email.CONTACT_ID + " = ?",
                        new String[]{String.valueOf(contactId)}, null)) {
                    if (ec != null) {
                        while (ec.moveToNext()) {
                            String email = normalizeToken(ec.getString(0));
                            if (!TextUtils.isEmpty(email)) emails.add(email);
                        }
                    }
                }
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Missing READ_CONTACTS permission when building contact index", e);
        } catch (Exception e) {
            Log.w(TAG, "Failed to query contact metadata for " + storedLookupKey, e);
        }

        Set<String> lookupKeys = new HashSet<>();
        addLookupParts(lookupKeys, storedLookupKey);
        addLookupParts(lookupKeys, currentLookupKey);
        return new ContactRecord(
                storedLookupKey,
                currentLookupKey,
                contactId,
                normalizeToken(displayName),
                lookupKeys,
                phones,
                emails,
                callAnim,
                notifAnim,
                essentialIcon);
    }

    private static void addLookupParts(Set<String> target, String key) {
        if (TextUtils.isEmpty(key)) return;
        target.add(key);
        if (key.indexOf('.') >= 0) {
            for (String part : key.split("\\.")) {
                if (!part.isEmpty()) target.add(part);
            }
        }
    }

    // =========================================================================
    // Incoming Call Matching
    // =========================================================================

    /**
     * Fast in-memory match of an incoming phone number against contacts with a
     * configured call animation override.
     */
    public String matchCallAnimation(String incomingNumber) {
        if (TextUtils.isEmpty(incomingNumber)) return null;
        List<ContactRecord> records = mRecords;
        if (records.isEmpty()) return null;
        for (ContactRecord record : records) {
            if (TextUtils.isEmpty(record.callAnimation)) continue;
            for (String phone : record.phoneNumbers) {
                if (PhoneNumberUtils.compare(mContext, incomingNumber, phone)) {
                    return record.callAnimation;
                }
            }
        }
        return null;
    }

    /**
     * Direct ContactsProvider PhoneLookup fallback (call on a background thread).
     */
    public String matchCallAnimationDirect(String incomingNumber) {
        if (TextUtils.isEmpty(incomingNumber)) return null;
        Set<String> configured = AnimationOverridesStore.getCallOverrideContacts(mPrefs);
        if (configured.isEmpty()) return null;

        try {
            Uri uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(incomingNumber));
            ContentResolver cr = mContext.getContentResolver();
            try (Cursor cursor = cr.query(uri,
                    new String[]{
                            ContactsContract.PhoneLookup._ID,
                            ContactsContract.PhoneLookup.LOOKUP_KEY
                    }, null, null, null)) {
                if (cursor != null) {
                    List<ContactRecord> records = mRecords;
                    while (cursor.moveToNext()) {
                        long id = cursor.getLong(0);
                        String lookupKey = cursor.getString(1);
                        if (!TextUtils.isEmpty(lookupKey) && configured.contains(lookupKey)) {
                            String style = AnimationOverridesStore.getContactCallAnimation(
                                    mPrefs, lookupKey);
                            if (!TextUtils.isEmpty(style)) return style;
                        }
                        for (ContactRecord record : records) {
                            if (TextUtils.isEmpty(record.callAnimation)) continue;
                            if ((id >= 0 && record.contactId == id)
                                    || record.matchesLookupKey(lookupKey)) {
                                return record.callAnimation;
                            }
                        }
                    }
                }
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Missing READ_CONTACTS permission for PhoneLookup", e);
        } catch (Exception e) {
            Log.w(TAG, "PhoneLookup failed", e);
        }
        return null;
    }

    // =========================================================================
    // Incoming Notification Matching
    // =========================================================================

    /**
     * Fast in-memory match of an incoming notification against contacts with a
     * configured notification animation override.
     */
    public String matchNotificationAnimation(StatusBarNotification sbn) {
        return matchNotificationValue(sbn, EXTRACT_NOTIF_ANIMATION);
    }

    /**
     * Fast in-memory match of an active notification against contacts with a
     * configured essential notification icon override.
     */
    public String matchEssentialIcon(StatusBarNotification sbn) {
        return matchNotificationValue(sbn, EXTRACT_ESSENTIAL_ICON);
    }

    private String matchNotificationValue(StatusBarNotification sbn,
            RecordValueExtractor extractor) {
        if (sbn == null) return null;
        Notification notification = sbn.getNotification();
        if (notification == null || notification.extras == null) return null;
        List<ContactRecord> records = mRecords;
        if (records.isEmpty()) return null;

        boolean hasAny = false;
        for (ContactRecord r : records) {
            if (!TextUtils.isEmpty(extractor.extract(r))) {
                hasAny = true;
                break;
            }
        }
        if (!hasAny) return null;

        Bundle extras = notification.extras;

        // 1. CallStyle caller person (VoIP / missed call notifications)
        Person callPerson = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person.class);
        if (callPerson != null) {
            String matched = matchPerson(callPerson, records, extractor);
            if (matched != null) return matched;
        }

        // 2. MessagingStyle latest non-self sender
        boolean sawRemoteMessagingSender = false;
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            Person self = extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person.class);
            for (int i = messages.length - 1; i >= 0; i--) {
                if (!(messages[i] instanceof Bundle)) continue;
                Bundle msg = (Bundle) messages[i];
                Person sender = msg.getParcelable("sender_person", Person.class);
                if (sender != null) {
                    if (isSamePerson(sender, self)) continue;
                    sawRemoteMessagingSender = true;
                    String matched = matchPerson(sender, records, extractor);
                    if (matched != null) return matched;
                    break;
                }
                CharSequence senderName = msg.getCharSequence("sender");
                if (!TextUtils.isEmpty(senderName)) {
                    if (self != null && self.getName() != null
                            && normalizeToken(senderName.toString())
                                    .equals(normalizeToken(self.getName().toString()))) {
                        continue;
                    }
                    sawRemoteMessagingSender = true;
                    String matched = matchNameOrIdentifier(
                            senderName.toString(), records, extractor);
                    if (matched != null) return matched;
                    break;
                }
            }
        }

        boolean isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false);

        // 3. EXTRA_PEOPLE_LIST (for 1:1 chats, single-person lists, or non-group notifications)
        ArrayList<Person> people = extras.getParcelableArrayList(
                Notification.EXTRA_PEOPLE_LIST, Person.class);
        if (people != null && !people.isEmpty() && (!isGroup || people.size() == 1)) {
            for (Person person : people) {
                if (person == null) continue;
                String matched = matchPerson(person, records, extractor);
                if (matched != null) return matched;
            }
        }

        // 4. Legacy EXTRA_PEOPLE string URIs
        if (!isGroup) {
            @SuppressWarnings("deprecation")
            String[] legacyPeople = extras.getStringArray(Notification.EXTRA_PEOPLE);
            if (legacyPeople != null) {
                for (String uriStr : legacyPeople) {
                    String matched = matchUriString(uriStr, records, extractor);
                    if (matched != null) return matched;
                }
            }
        }

        // 5. Fallback to EXTRA_TITLE when not a group conversation with a different sender
        if (!isGroup && !sawRemoteMessagingSender) {
            CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
            if (!TextUtils.isEmpty(title)) {
                String matched = matchNameOrIdentifier(title.toString(), records, extractor);
                if (matched != null) return matched;
            }
        }

        return null;
    }

    private String matchPerson(Person person, List<ContactRecord> records,
            RecordValueExtractor extractor) {
        if (person == null) return null;
        String uriStr = person.getUri();
        if (!TextUtils.isEmpty(uriStr)) {
            String matched = matchUriString(uriStr, records, extractor);
            if (matched != null) return matched;
        }
        CharSequence name = person.getName();
        if (!TextUtils.isEmpty(name)) {
            return matchNameOrIdentifier(name.toString(), records, extractor);
        }
        return null;
    }

    private String matchUriString(String uriStr, List<ContactRecord> records,
            RecordValueExtractor extractor) {
        if (TextUtils.isEmpty(uriStr)) return null;
        String trimmed = uriStr.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if (lower.startsWith("tel:")) {
            String number = Uri.decode(trimmed.substring(4));
            return matchPhoneNumber(number, records, extractor);
        }
        if (lower.startsWith("mailto:")) {
            String email = normalizeToken(Uri.decode(trimmed.substring(7)));
            return matchEmail(email, records, extractor);
        }

        Uri uri = Uri.parse(trimmed);
        if ("content".equalsIgnoreCase(uri.getScheme())
                && ContactsContract.AUTHORITY.equals(uri.getAuthority())) {
            List<String> segments = uri.getPathSegments();
            if (segments != null && segments.size() >= 3
                    && "contacts".equals(segments.get(0))
                    && "lookup".equals(segments.get(1))) {
                String lookupKey = segments.get(2);
                long id = -1L;
                if (segments.size() >= 4) {
                    try { id = Long.parseLong(segments.get(3)); } catch (NumberFormatException ignored) {}
                }
                for (ContactRecord record : records) {
                    String value = extractor.extract(record);
                    if (TextUtils.isEmpty(value)) continue;
                    if (record.matchesLookupKey(lookupKey)
                            || (id >= 0 && record.contactId == id)) {
                        return value;
                    }
                }
            } else if (segments != null && segments.size() >= 2
                    && "contacts".equals(segments.get(0))) {
                try {
                    long id = Long.parseLong(segments.get(1));
                    for (ContactRecord record : records) {
                        String value = extractor.extract(record);
                        if (TextUtils.isEmpty(value)) continue;
                        if (record.contactId == id) return value;
                    }
                } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private String matchNameOrIdentifier(String text, List<ContactRecord> records,
            RecordValueExtractor extractor) {
        String normalized = normalizeToken(text);
        if (TextUtils.isEmpty(normalized)) return null;

        for (ContactRecord record : records) {
            String value = extractor.extract(record);
            if (TextUtils.isEmpty(value)) continue;
            if (!TextUtils.isEmpty(record.normalizedName)
                    && normalized.equals(record.normalizedName)) {
                return value;
            }
        }
        if (normalized.indexOf('@') > 0) {
            String matched = matchEmail(normalized, records, extractor);
            if (matched != null) return matched;
        }
        if (looksLikePhoneNumber(text)) {
            return matchPhoneNumber(text, records, extractor);
        }
        return null;
    }

    private String matchPhoneNumber(String candidate, List<ContactRecord> records,
            RecordValueExtractor extractor) {
        if (TextUtils.isEmpty(candidate)) return null;
        for (ContactRecord record : records) {
            String value = extractor.extract(record);
            if (TextUtils.isEmpty(value)) continue;
            for (String phone : record.phoneNumbers) {
                if (PhoneNumberUtils.compare(mContext, candidate, phone)) {
                    return value;
                }
            }
        }
        return null;
    }

    private static String matchEmail(String normalizedEmail, List<ContactRecord> records,
            RecordValueExtractor extractor) {
        if (TextUtils.isEmpty(normalizedEmail)) return null;
        for (ContactRecord record : records) {
            String value = extractor.extract(record);
            if (TextUtils.isEmpty(value)) continue;
            if (record.emails.contains(normalizedEmail)) {
                return value;
            }
        }
        return null;
    }

    private static boolean isSamePerson(Person a, Person b) {
        if (a == null || b == null) return false;
        if (!TextUtils.isEmpty(a.getKey()) && a.getKey().equals(b.getKey())) return true;
        if (!TextUtils.isEmpty(a.getUri()) && a.getUri().equals(b.getUri())) return true;
        return Objects.equals(a.getName(), b.getName()) && a.getName() != null;
    }

    private static boolean looksLikePhoneNumber(String text) {
        int digits = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
            } else if (c != '+' && c != '-' && c != '(' && c != ')' && c != ' ' && c != '.') {
                return false;
            }
        }
        return digits >= 5;
    }

    private static String normalizeToken(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    // =========================================================================
    // UI Contact Resolution Helpers
    // =========================================================================

    /** Resolves lookup key and display name from a contact picker result URI. */
    public static PickedContact resolveContactFromUri(Context context, Uri contactUri) {
        if (context == null || contactUri == null) return null;
        try (Cursor cursor = context.getContentResolver().query(contactUri,
                new String[]{
                        ContactsContract.Contacts.LOOKUP_KEY,
                        ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
                }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String lookupKey = cursor.getString(0);
                String name = cursor.getString(1);
                if (!TextUtils.isEmpty(lookupKey)) {
                    return new PickedContact(lookupKey,
                            TextUtils.isEmpty(name) ? lookupKey : name);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to read picked contact URI", e);
        }
        return null;
    }

    /** Loads the live display name and circular avatar drawable for a stored contact. */
    public static ContactDisplayInfo loadContactDisplayInfo(Context context, String lookupKey,
            String fallbackName, int avatarSizePx) {
        String displayName = !TextUtils.isEmpty(fallbackName) ? fallbackName : lookupKey;
        Drawable avatar = null;
        try {
            ContentResolver cr = context.getContentResolver();
            Uri contactUri = resolveContactUri(cr, lookupKey);
            if (contactUri != null) {
                String photoUriStr = null;
                try (Cursor cursor = cr.query(contactUri,
                        new String[]{
                                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                                ContactsContract.Contacts.PHOTO_THUMBNAIL_URI
                        }, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        String resolved = cursor.getString(0);
                        if (!TextUtils.isEmpty(resolved)) displayName = resolved;
                        photoUriStr = cursor.getString(1);
                    }
                }
                if (!TextUtils.isEmpty(photoUriStr)) {
                    avatar = loadCircularPhoto(context, Uri.parse(photoUriStr), avatarSizePx);
                }
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Missing READ_CONTACTS permission for display info", e);
        } catch (Exception e) {
            Log.w(TAG, "Failed to load contact display info for " + lookupKey, e);
        }
        if (avatar == null) {
            avatar = context.getDrawable(R.drawable.ic_person);
        }
        return new ContactDisplayInfo(lookupKey, displayName, avatar);
    }

    private static Uri resolveContactUri(ContentResolver cr, String lookupKey) {
        if (TextUtils.isEmpty(lookupKey)) return null;
        try {
            Uri lookupUri = ContactsContract.Contacts.getLookupUri(0, lookupKey);
            Uri resolved = ContactsContract.Contacts.lookupContact(cr, lookupUri);
            if (resolved != null) return resolved;
        } catch (Exception ignored) {}

        try (Cursor cursor = cr.query(ContactsContract.Contacts.CONTENT_URI,
                new String[]{ContactsContract.Contacts._ID},
                ContactsContract.Contacts.LOOKUP_KEY + " = ?",
                new String[]{lookupKey}, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI,
                        String.valueOf(cursor.getLong(0)));
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static Drawable loadCircularPhoto(Context context, Uri photoUri, int sizePx) {
        int size = Math.max(48, sizePx);
        try (InputStream stream = context.getContentResolver().openInputStream(photoUri)) {
            if (stream == null) return null;
            Bitmap decoded = BitmapFactory.decodeStream(stream);
            if (decoded == null) return null;
            Bitmap output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(output);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                float radius = size / 2f;
                canvas.drawCircle(radius, radius, radius, paint);
                paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));

                int srcW = decoded.getWidth();
                int srcH = decoded.getHeight();
                int crop = Math.min(srcW, srcH);
                int left = (srcW - crop) / 2;
                int top = (srcH - crop) / 2;
                Rect src = new Rect(left, top, left + crop, top + crop);
                Rect dst = new Rect(0, 0, size, size);
                canvas.drawBitmap(decoded, src, dst, paint);
                return new BitmapDrawable(context.getResources(), output);
            } finally {
                decoded.recycle();
            }
        } catch (Exception e) {
            return null;
        }
    }
}
