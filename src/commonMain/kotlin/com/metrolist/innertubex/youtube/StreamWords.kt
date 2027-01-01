package com.metrolist.innertubex.youtube

/**
 * What YouTube writes before or after the age of a stream that is over, such as "Streamed 2 years ago". Nothing else in
 * its answers tells such a video from an upload. One entry can cover several of the languages YouTube offers.
 */
private val STREAMED_BY_INITIAL =
    listOf(
        "stream",
        "gestroom",
        "تم البث",
        "ষ্ট্ৰীম",
        "Yayım vaxtı",
        "Трансляцыя",
        "Предавано поточно",
        "স্ট্রীম",
        "Preneseno",
        "Emès",
        "Vysíláno",
        "Μεταδόθηκε",
        "Emitido",
        "Otseülekanne",
        "igorri zen",
        "پخش جریانی",
        "Striimattu",
        "Diffusé",
        "Emitiuse",
        "સ્ટ્રીમ",
        "שודר",
        "स्ट्रीम",
        "Հեռարձակում",
        "Streymt",
        "配信済み",
        "სტრიმინგი",
        "Көрсетілген",
        "ផ្សាយផ្ទាល់",
        "ಸ್ಟ್ರೀಮ್",
        "스트리밍",
        "көрсөтүлдү",
        "ຖ່າຍທອດ",
        "Perduota srautu",
        "Straumēts",
        "Стримувано",
        "സ്\u200cട്രീം",
        "дамжууллаа",
        "प्रवाहित",
        "Distrim",
        "ထုတ်လွှင့်",
        "स्ट्रिम",
        "Strømmet",
        "ଷ୍ଟ୍ରିମ୍",
        "ਸਟ੍ਰੀਮ",
        "Transmisja",
        "Transmitido",
        "Transmis live",
        "Трансляция",
        "ප්\u200dරවාහය",
        "Pretočno",
        "Transmetuar",
        "Стримовано",
        "Strimovano",
        "Ilitiririshwa",
        "ஸ்ட்ரீம்",
        "స్ట్రీమ్",
        "สตรีม",
        "yayınlandı",
        "Трансляція",
        "سلسلہ بندی",
        "Translatsiya",
        "trực tiếp",
        "直播",
        "串流",
        "Kusakazwe",
    ).groupBy { it.first().initialBucket() }
        .let { groups -> Array(256) { groups[it]?.toTypedArray() } }

// Index the low byte of the case-folded initial. regionMatches checks the full word on collisions.
private fun Char.initialBucket(): Int = uppercaseChar().lowercaseChar().code and 0xff

/** Whether [details], the views and age of a video, say that it was streamed. */
internal fun saysStreamed(details: String?): Boolean {
    if (details == null) return false
    for (index in details.indices) {
        val words = STREAMED_BY_INITIAL[details[index].initialBucket()] ?: continue
        if (words.any { details.regionMatches(index, it, 0, it.length, ignoreCase = true) }) return true
    }
    return false
}
