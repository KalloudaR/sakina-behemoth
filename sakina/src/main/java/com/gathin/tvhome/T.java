package com.gathin.tvhome;

import android.content.Context;

/** The only two languages: English and Arabic. */
enum T {
    FINDING("Finding your location…", "جارٍ تحديد موقعك…"),
    LOADING("Loading weather…", "جارٍ تحميل الطقس…"),
    OFFLINE("No internet – trying again", "لا يوجد إنترنت – تتم المحاولة مجددًا"),
    ADD_APPS("Add apps", "إضافة تطبيقات"),
    ADD_HINT("Press OK to add or remove an app. Press Back when finished.", "اضغط موافق لإضافة تطبيق أو إزالته. اضغط رجوع عند الانتهاء."),
    SETTINGS("Settings", "الإعدادات"),
    LANGUAGE("Language", "اللغة"),
    LOCATION("Location", "الموقع"),
    AUTOMATIC("Automatic", "تلقائي"),
    AUTO_NET("Automatic (from the internet)", "تلقائي (من الإنترنت)"),
    ENTER_CITY("Enter city or ZIP code", "أدخل المدينة أو الرمز البريدي"),
    SEARCH("Search", "بحث"),
    CANCEL("Cancel", "إلغاء"),
    NOT_FOUND("Place not found", "لم يتم العثور على المكان"),
    UNIT("Temperature", "درجة الحرارة"),
    METHOD("Prayer calculation", "طريقة حساب الصلاة"),
    ASR("Asr time", "وقت العصر"),
    ASR_STD("Standard (Shafi, Maliki, Hanbali)", "الجمهور (شافعي، مالكي، حنبلي)"),
    ASR_HANAFI("Hanafi", "حنفي"),
    ADHAN("Adhan at prayer times", "الأذان في أوقات الصلاة"),
    REMIND("Reminder 10 minutes before", "تذكير قبل 10 دقائق"),
    TEST_REMIND("Play reminder now", "تشغيل التذكير الآن"),
    REMIND_TITLE("PREPARE FOR PRAYER", "استعد للصلاة"),
    IN_MINUTES("%1$s in %2$s minutes", "%1$s بعد %2$s دقائق"),
    TIME_LEFT("Time left to %s", "الوقت المتبقي لصلاة %s"),
    TEST_ADHAN("Play adhan now", "تشغيل الأذان الآن"),
    VERSE("Daily verse", "آية اليوم"),
    HIDE("Hide everything after 15 seconds", "إخفاء كل شيء بعد 15 ثانية"),
    AWAKE("Keep the screen on (no Fire TV screensaver)", "إبقاء الشاشة مضاءة (بدون شاشة توقف فاير تي في)"),
    ON("On", "مفعّل"),
    OFF("Off", "متوقف"),
    PHOTO("Background photo", "صورة الخلفية"),
    OPEN("Open", "فتح"),
    MOVE_BACK("Move earlier", "نقل إلى الأمام"),
    MOVE_NEXT("Move later", "نقل إلى الخلف"),
    REMOVE("Remove from home", "إزالة من الشاشة"),
    FAJR("Fajr", "الفجر"),
    SUNRISE("Sunrise", "الشروق"),
    DHUHR("Dhuhr", "الظهر"),
    ASR_P("Asr", "العصر"),
    MAGHRIB("Maghrib", "المغرب"),
    ISHA("Isha", "العشاء"),
    PRAYER_TIMES("Prayer times", "أوقات الصلاة"),
    ADHAN_TITLE("ADHAN", "الأذان"),
    DISMISS("Press Back or OK to stop", "اضغط رجوع أو موافق للإيقاف"),
    TODAY("Today", "اليوم"),
    NOW("Now", "الآن"),
    FEELS("Feels like", "الإحساس"),
    HUMIDITY("Humidity", "الرطوبة"),
    WIND("Wind", "الرياح"),
    RAIN("Rain", "المطر"),
    MPH("mph", "ميل/س"),
    KMH("km/h", "كم/س"),
    CLEAR("Clear", "صافٍ"),
    MOSTLY_CLEAR("Mostly clear", "صافٍ غالبًا"),
    PARTLY("Partly cloudy", "غائم جزئيًا"),
    CLOUDY("Cloudy", "غائم"),
    FOG("Fog", "ضباب"),
    DRIZZLE("Drizzle", "رذاذ"),
    RAINY("Rain", "مطر"),
    HEAVY_RAIN("Heavy rain", "مطر غزير"),
    ICE("Freezing rain", "مطر متجمد"),
    SNOW("Snow", "ثلج"),
    SHOWERS("Showers", "زخات مطر"),
    STORM("Thunderstorm", "عاصفة رعدية");

    final String en, ar;

    T(String en, String ar) {
        this.en = en;
        this.ar = ar;
    }

    String in(Context c) { return Prefs.arabic(c) ? ar : en; }
}
