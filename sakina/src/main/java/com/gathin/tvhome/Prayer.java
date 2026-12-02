package com.gathin.tvhome;

import java.util.Calendar;
import java.util.TimeZone;

/** Prayer times worked out on the device from coordinates and date; needs no internet. */
final class Prayer {
    static final int FAJR = 0, SUNRISE = 1, DHUHR = 2, ASR = 3, MAGHRIB = 4, ISHA = 5;

    /** id, Fajr angle, Isha angle (or minutes after Maghrib when negative), English, Arabic, countries. */
    static final Object[][] METHODS = {
            {"ISNA", 15.0, 15.0, "ISNA (North America)", "الجمعية الإسلامية لأمريكا الشمالية", "US CA MX"},
            {"MWL", 18.0, 17.0, "Muslim World League", "رابطة العالم الإسلامي", ""},
            {"EGYPT", 19.5, 17.5, "Egyptian Authority", "الهيئة المصرية العامة للمساحة", "EG SD SS LY SY LB IQ PS"},
            {"MAKKAH", 18.5, -90.0, "Umm al-Qura, Makkah", "أم القرى، مكة المكرمة", "SA YE BH OM"},
            {"KARACHI", 18.0, 18.0, "Karachi University", "جامعة العلوم الإسلامية، كراتشي", "PK IN BD AF LK NP"},
            {"DUBAI", 18.2, 18.2, "United Arab Emirates", "الإمارات العربية المتحدة", "AE"},
            {"KUWAIT", 18.0, 17.5, "Kuwait", "الكويت", "KW"},
            {"QATAR", 18.0, -90.0, "Qatar", "قطر", "QA"},
            {"JORDAN", 18.0, 18.0, "Jordan", "الأردن", "JO"},
            {"MOROCCO", 19.0, 17.0, "Morocco", "المغرب", "MA"},
            {"TUNISIA", 18.0, 18.0, "Tunisia", "تونس", "TN"},
            {"ALGERIA", 18.0, 17.0, "Algeria", "الجزائر", "DZ"},
            {"TURKEY", 18.0, 17.0, "Turkey", "تركيا", "TR"},
            {"FRANCE", 12.0, 12.0, "France (UOIF)", "اتحاد المنظمات الإسلامية في فرنسا", "FR"},
            {"SEASIA", 20.0, 18.0, "South-East Asia", "جنوب شرق آسيا", "MY SG ID BN"},
    };

    private Prayer() {}

    static Object[] method(String id, String country) {
        Object[] world = METHODS[1];
        for (Object[] m : METHODS) {
            if (m[0].equals(id)) return m;
            if ("auto".equals(id) && country.length() == 2 && ((String) m[5]).contains(country)) return m;
        }
        return world;
    }

    /** Six times in milliseconds for the day of {@code day}, in {@code zone}. */
    static long[] times(double lat, double lon, Calendar day, TimeZone zone, double fajrAngle, double ishaAngle, boolean hanafi) {
        Calendar c = Calendar.getInstance(zone);
        c.set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH), 12, 0, 0);
        c.set(Calendar.MILLISECOND, 0);
        double tz = zone.getOffset(c.getTimeInMillis()) / 3600000.0;
        int y = c.get(Calendar.YEAR), m = c.get(Calendar.MONTH) + 1, d = c.get(Calendar.DAY_OF_MONTH);
        if (m <= 2) { y--; m += 12; }
        double a = Math.floor(y / 100.0);
        double jd = Math.floor(365.25 * (y + 4716)) + Math.floor(30.6001 * (m + 1)) + d + (2 - a + Math.floor(a / 4)) - 1524.5 - lon / 360.0;

        double sunrise = sun(jd, lat, 0.833, 6 / 24.0, true);
        double sunset = sun(jd, lat, 0.833, 18 / 24.0, false);
        double noon = noon(jd, 12 / 24.0);
        double fajr = sun(jd, lat, fajrAngle, 5 / 24.0, true);
        double isha = ishaAngle < 0 ? sunset - ishaAngle / 60.0 : sun(jd, lat, ishaAngle, 18 / 24.0, false);
        double decl = Math.toRadians(declEqt(jd + 13 / 24.0)[0]);
        double asrAngle = -Math.toDegrees(Math.atan(1.0 / ((hanafi ? 2 : 1) + Math.tan(Math.abs(Math.toRadians(lat) - decl)))));
        double asr = sun(jd, lat, asrAngle, 13 / 24.0, false);

        // Far north and south the sun may not get low enough: use a share of the night instead.
        double night = fix(sunrise - sunset, 24);
        if (Double.isNaN(fajr) || fix(sunrise - fajr, 24) > fajrAngle / 60 * night) fajr = sunrise - fajrAngle / 60 * night;
        if (ishaAngle > 0 && (Double.isNaN(isha) || fix(isha - sunset, 24) > ishaAngle / 60 * night)) isha = sunset + ishaAngle / 60 * night;

        double[] h = {fajr, sunrise, noon, asr, sunset, isha};
        long[] out = new long[6];
        for (int i = 0; i < 6; i++) {
            if (Double.isNaN(h[i])) return null;
            double hours = h[i] + tz - lon / 15.0;
            out[i] = c.getTimeInMillis() + Math.round((hours - 12.0) * 60.0) * 60000L;
        }
        return out;
    }

    private static double sun(double jd, double lat, double angle, double t, boolean before) {
        double dec = Math.toRadians(declEqt(jd + t)[0]), la = Math.toRadians(lat);
        double x = (-Math.sin(Math.toRadians(angle)) - Math.sin(dec) * Math.sin(la)) / (Math.cos(dec) * Math.cos(la));
        double off = Math.toDegrees(Math.acos(x)) / 15.0;
        return noon(jd, t) + (before ? -off : off);
    }

    private static double noon(double jd, double t) { return fix(12 - declEqt(jd + t)[1], 24); }

    private static double[] declEqt(double jd) {
        double D = jd - 2451545.0;
        double g = Math.toRadians(fix(357.529 + 0.98560028 * D, 360));
        double q = fix(280.459 + 0.98564736 * D, 360);
        double L = Math.toRadians(fix(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g), 360));
        double e = Math.toRadians(23.439 - 0.00000036 * D);
        double ra = fix(Math.toDegrees(Math.atan2(Math.cos(e) * Math.sin(L), Math.cos(L))) / 15.0, 24);
        double eqt = q / 15.0 - ra;
        if (eqt > 12) eqt -= 24;
        if (eqt < -12) eqt += 24;
        return new double[]{Math.toDegrees(Math.asin(Math.sin(e) * Math.sin(L))), eqt};
    }

    private static double fix(double v, double max) {
        v = v % max;
        return v < 0 ? v + max : v;
    }
}
