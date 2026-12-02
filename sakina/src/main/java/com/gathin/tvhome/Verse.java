package com.gathin.tvhome;

import java.util.Calendar;

final class Verse {
    /** English reference, Arabic reference, Arabic, English. */
    private static final String[][] ALL = {
            {"AL-BAQARAH 2:152", "البقرة 2:152", "فَاذْكُرُونِي أَذْكُرْكُمْ وَاشْكُرُوا لِي وَلَا تَكْفُرُونِ", "So remember Me; I will remember you. And be grateful to Me and do not deny Me."},
            {"ASH-SHARH 94:5-6", "الشرح 94:5-6", "فَإِنَّ مَعَ الْعُسْرِ يُسْرًا • إِنَّ مَعَ الْعُسْرِ يُسْرًا", "For indeed, with hardship will be ease. Indeed, with hardship will be ease."},
            {"AR-RA'D 13:28", "الرعد 13:28", "أَلَا بِذِكْرِ اللَّهِ تَطْمَئِنُّ الْقُلُوبُ", "Unquestionably, by the remembrance of Allah hearts find rest."},
            {"AT-TALAQ 65:3", "الطلاق 65:3", "وَمَن يَتَوَكَّلْ عَلَى اللَّهِ فَهُوَ حَسْبُهُ", "And whoever relies upon Allah - then He is sufficient for him."},
            {"AL-BAQARAH 2:286", "البقرة 2:286", "لَا يُكَلِّفُ اللَّهُ نَفْسًا إِلَّا وُسْعَهَا", "Allah does not burden a soul beyond that it can bear."},
            {"IBRAHIM 14:7", "إبراهيم 14:7", "لَئِن شَكَرْتُمْ لَأَزِيدَنَّكُمْ", "If you are grateful, I will surely increase you in favor."},
            {"AZ-ZUMAR 39:53", "الزمر 39:53", "لَا تَقْنَطُوا مِن رَّحْمَةِ اللَّهِ ۚ إِنَّ اللَّهَ يَغْفِرُ الذُّنُوبَ جَمِيعًا", "Do not despair of the mercy of Allah. Indeed, Allah forgives all sins."},
            {"AL-IMRAN 3:139", "آل عمران 3:139", "وَلَا تَهِنُوا وَلَا تَحْزَنُوا وَأَنتُمُ الْأَعْلَوْنَ إِن كُنتُم مُّؤْمِنِينَ", "Do not weaken and do not grieve, and you will be superior if you are believers."},
            {"AL-BAQARAH 2:186", "البقرة 2:186", "وَإِذَا سَأَلَكَ عِبَادِي عَنِّي فَإِنِّي قَرِيبٌ ۖ أُجِيبُ دَعْوَةَ الدَّاعِ إِذَا دَعَانِ", "When My servants ask you concerning Me, indeed I am near. I respond to the call of the caller."},
            {"AL-ANBIYA 21:87", "الأنبياء 21:87", "لَّا إِلَٰهَ إِلَّا أَنتَ سُبْحَانَكَ إِنِّي كُنتُ مِنَ الظَّالِمِينَ", "There is no deity except You; exalted are You. Indeed, I have been of the wrongdoers."},
            {"AL-MUDDATHTHIR 74:56", "المدثر 74:56", "هُوَ أَهْلُ التَّقْوَىٰ وَأَهْلُ الْمَغْفِرَةِ", "He is worthy of fear and worthy of granting forgiveness."},
            {"AL-FURQAN 25:74", "الفرقان 25:74", "رَبَّنَا هَبْ لَنَا مِنْ أَزْوَاجِنَا وَذُرِّيَّاتِنَا قُرَّةَ أَعْيُنٍ", "Our Lord, grant us from among our spouses and offspring comfort to our eyes."},
            {"AL-ISRA 17:24", "الإسراء 17:24", "رَّبِّ ارْحَمْهُمَا كَمَا رَبَّيَانِي صَغِيرًا", "My Lord, have mercy upon them as they brought me up when I was small."},
            {"TA-HA 20:114", "طه 20:114", "رَّبِّ زِدْنِي عِلْمًا", "My Lord, increase me in knowledge."},
    };

    private Verse() {}

    static String[] today() { return ALL[Calendar.getInstance().get(Calendar.DAY_OF_YEAR) % ALL.length]; }
}
