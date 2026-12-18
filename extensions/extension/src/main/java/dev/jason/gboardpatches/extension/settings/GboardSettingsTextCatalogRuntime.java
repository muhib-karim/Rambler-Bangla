package dev.jason.gboardpatches.extension.settings;

import android.content.Context;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/**
 * Runtime loader and lookup engine for binary GZIP settings-text locale catalogs generated at
 * build time into {@link GboardSettingsTextCatalog}.
 */
final class GboardSettingsTextCatalogRuntime {
    private static final int MAGIC = 0x47535431;
    private static final int PLURAL_CATEGORY_COUNT = 6;
    private static final int QTY_ONE = 1;
    private static final int QTY_FEW = 3;
    private static final int QTY_MANY = 4;
    private static final int QTY_OTHER = 5;
    private static final String ASSET_DIR = "gboard-settings-text/";
    private static final String ASSET_EXT = ".bin.gz";
    private static final Object NO_METHOD = new Object();

    private static volatile Object activityThreadMethod;
    private static volatile Object appGlobalsMethod;
    private static volatile Context cachedApplicationContext;

    private final String[] supportedLanguageTags;
    private final int[] stringResIds;
    private final int[] pluralResIds;
    private final int indexTableSize;
    private final int indexTableMask;
    private final ConcurrentHashMap<String, LocaleData> localeCache = new ConcurrentHashMap<>();
    private volatile int[] stringIndexKeys;
    private volatile int[] stringIndexValues;

    private static final class LocaleData {
        final String[] strings;
        final String[][] plurals;

        LocaleData(String[] strings, String[][] plurals) {
            this.strings = strings;
            this.plurals = plurals;
        }
    }

    GboardSettingsTextCatalogRuntime(
            String[] supportedLanguageTags,
            int[] stringResIds,
            int[] pluralResIds,
            int indexTableSize) {
        this.supportedLanguageTags = supportedLanguageTags;
        this.stringResIds = stringResIds;
        this.pluralResIds = pluralResIds;
        this.indexTableSize = indexTableSize;
        this.indexTableMask = indexTableSize - 1;
    }

    String[] supportedLanguageTags() {
        return supportedLanguageTags.clone();
    }

    boolean isSupportedLanguageTag(String languageTag) {
        if (languageTag == null) {
            return false;
        }
        for (String tag : supportedLanguageTags) {
            if (tag.equals(languageTag)) {
                return true;
            }
        }
        return false;
    }

    String template(int resId, String languageTag) {
        int index = indexOfString(resId);
        if (index < 0) {
            return null;
        }
        if (languageTag != null && !"en".equals(languageTag)) {
            LocaleData localized = localeFor(languageTag);
            if (localized != null) {
                String value = localized.strings[index];
                if (value != null) {
                    return value;
                }
            }
        }
        LocaleData english = localeFor("en");
        return english != null ? english.strings[index] : null;
    }

    String quantityTemplate(int resId, String languageTag, int quantity) {
        int index = indexOfPlural(resId);
        if (index < 0) {
            return null;
        }
        if (languageTag != null && !"en".equals(languageTag)) {
            LocaleData localized = localeFor(languageTag);
            if (localized != null) {
                String[] forms = localized.plurals[index];
                if (forms != null) {
                    int category = pluralCategoryIndex(languageTag, quantity);
                    if (category != QTY_OTHER && forms[category] != null) {
                        return forms[category];
                    }
                    if (forms[QTY_OTHER] != null) {
                        return forms[QTY_OTHER];
                    }
                    for (String form : forms) {
                        if (form != null) {
                            return form;
                        }
                    }
                }
            }
        }
        LocaleData english = localeFor("en");
        if (english == null) {
            return null;
        }
        String[] forms = english.plurals[index];
        if (forms == null) {
            return null;
        }
        String enOther = forms[QTY_OTHER];
        String enOne = forms[QTY_ONE] != null ? forms[QTY_ONE] : enOther;
        return quantity == 1 ? enOne : enOther;
    }

    private LocaleData localeFor(String languageTag) {
        if (!isSupportedLanguageTag(languageTag)) {
            return null;
        }
        LocaleData cached = localeCache.get(languageTag);
        if (cached != null) {
            return cached;
        }
        LocaleData loaded = loadLocale(languageTag);
        if (loaded == null) {
            return null;
        }
        LocaleData existing = localeCache.putIfAbsent(languageTag, loaded);
        return existing != null ? existing : loaded;
    }

    private LocaleData loadLocale(String languageTag) {
        String relativePath = ASSET_DIR + languageTag + ASSET_EXT;
        try (InputStream stream = openLocaleStream(relativePath)) {
            if (stream == null) {
                return null;
            }
            return readLocaleBinary(stream);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static InputStream openLocaleStream(String relativePath) {
        InputStream resource = GboardSettingsTextCatalogRuntime.class
                .getResourceAsStream("/" + relativePath);
        if (resource != null) {
            return resource;
        }
        Context context = applicationContext();
        if (context == null) {
            return null;
        }
        try {
            return context.getAssets().open(relativePath);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private LocaleData readLocaleBinary(InputStream raw) throws IOException {
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new GZIPInputStream(raw, 8192)))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Invalid settings text magic");
            }
            int stringCount = in.readInt();
            if (stringCount < 0 || stringCount > stringResIds.length) {
                throw new IOException("Invalid settings text string count");
            }
            String[] strings = new String[stringResIds.length];
            for (int i = 0; i < stringCount; i++) {
                int index = in.readInt();
                String value = in.readUTF();
                if (index >= 0 && index < strings.length) {
                    strings[index] = value;
                }
            }
            int pluralCount = in.readInt();
            if (pluralCount < 0 || pluralCount > pluralResIds.length) {
                throw new IOException("Invalid settings text plural count");
            }
            String[][] plurals = new String[pluralResIds.length][];
            for (int i = 0; i < pluralCount; i++) {
                int index = in.readInt();
                int qtyMask = in.readInt();
                String[] forms = new String[PLURAL_CATEGORY_COUNT];
                for (int cat = 0; cat < PLURAL_CATEGORY_COUNT; cat++) {
                    if ((qtyMask & (1 << cat)) != 0) {
                        forms[cat] = in.readUTF();
                    }
                }
                if (index >= 0 && index < plurals.length) {
                    plurals[index] = forms;
                }
            }
            return new LocaleData(strings, plurals);
        }
    }

    private static Context applicationContext() {
        Context cached = cachedApplicationContext;
        if (cached != null) {
            return cached;
        }
        Context resolved = invokeApplicationGetter(activityThreadCurrentApplicationMethod());
        if (resolved == null) {
            resolved = invokeApplicationGetter(appGlobalsInitialApplicationMethod());
        }
        if (resolved == null) {
            return null;
        }
        Context app = resolved.getApplicationContext();
        Context normalized = app != null ? app : resolved;
        if (Build.FINGERPRINT != null && !"robolectric".equals(Build.FINGERPRINT)) {
            cachedApplicationContext = normalized;
        }
        return normalized;
    }

    private static Method activityThreadCurrentApplicationMethod() {
        Object ref = activityThreadMethod;
        if (ref == null) {
            ref = resolveStaticMethod("android.app.ActivityThread", "currentApplication");
            activityThreadMethod = ref;
        }
        return ref instanceof Method m ? m : null;
    }

    private static Method appGlobalsInitialApplicationMethod() {
        Object ref = appGlobalsMethod;
        if (ref == null) {
            ref = resolveStaticMethod("android.app.AppGlobals", "getInitialApplication");
            appGlobalsMethod = ref;
        }
        return ref instanceof Method m ? m : null;
    }

    private static Object resolveStaticMethod(String className, String methodName) {
        try {
            return Class.forName(className).getDeclaredMethod(methodName);
        } catch (Throwable ignored) {
            return NO_METHOD;
        }
    }

    private static Context invokeApplicationGetter(Method method) {
        if (method == null) {
            return null;
        }
        try {
            Object value = method.invoke(null);
            return value instanceof Context c ? c : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int indexOfString(int resId) {
        int[] values = stringIndexValues;
        if (values == null) {
            ensureStringIndexTable();
            values = stringIndexValues;
        }
        int[] keys = stringIndexKeys;
        int slot = mix32(resId) & indexTableMask;
        while (true) {
            int index = values[slot];
            if (index < 0) {
                return -1;
            }
            if (keys[slot] == resId) {
                return index;
            }
            slot = (slot + 1) & indexTableMask;
        }
    }

    private synchronized void ensureStringIndexTable() {
        if (stringIndexValues != null) {
            return;
        }
        int[] keys = new int[indexTableSize];
        int[] values = new int[indexTableSize];
        Arrays.fill(values, -1);
        for (int index = 0; index < stringResIds.length; index++) {
            int resId = stringResIds[index];
            int slot = mix32(resId) & indexTableMask;
            while (values[slot] >= 0) {
                slot = (slot + 1) & indexTableMask;
            }
            keys[slot] = resId;
            values[slot] = index;
        }
        stringIndexKeys = keys;
        stringIndexValues = values;
    }

    private static int mix32(int value) {
        int h = value * 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    private int indexOfPlural(int resId) {
        for (int index = 0; index < pluralResIds.length; index++) {
            if (pluralResIds[index] == resId) {
                return index;
            }
        }
        return -1;
    }

    private static int pluralCategoryIndex(String languageTag, int quantity) {
        int abs = quantity == Integer.MIN_VALUE ? 0 : Math.abs(quantity);
        if (languageTag == null) {
            return abs == 1 ? QTY_ONE : QTY_OTHER;
        }
        int dash = languageTag.indexOf('-');
        String primary = dash >= 0 ? languageTag.substring(0, dash) : languageTag;
        if ("zh".equals(primary) || "ja".equals(primary) || "ko".equals(primary)
                || "vi".equals(primary) || "id".equals(primary) || "th".equals(primary)) {
            return QTY_OTHER;
        }
        if ("fr".equals(primary) || "pt".equals(primary)) {
            return (abs == 0 || abs == 1) ? QTY_ONE : QTY_OTHER;
        }
        if ("ru".equals(primary) || "uk".equals(primary)) {
            int mod10 = abs % 10;
            int mod100 = abs % 100;
            if (mod10 == 1 && mod100 != 11) {
                return QTY_ONE;
            }
            if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
                return QTY_FEW;
            }
            return QTY_MANY;
        }
        if ("pl".equals(primary)) {
            if (abs == 1) {
                return QTY_ONE;
            }
            int mod10 = abs % 10;
            int mod100 = abs % 100;
            if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
                return QTY_FEW;
            }
            return QTY_MANY;
        }
        return abs == 1 ? QTY_ONE : QTY_OTHER;
    }
}
