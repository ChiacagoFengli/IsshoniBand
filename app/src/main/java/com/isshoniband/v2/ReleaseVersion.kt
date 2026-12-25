package com.isshoniband.v2

/** 正式版用三段数字表示。安装包升降级仍由独立的 versionCode 决定。 */
internal data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int =
        compareValuesBy(this, other, ReleaseVersion::major, ReleaseVersion::minor, ReleaseVersion::patch)

    companion object {
        fun parse(text: String): ReleaseVersion? {
            if (text.length !in 5..32) return null
            val parts = text.split('.')
            if (parts.size != 3) return null
            val numbers = parts.map {
                val n = it.toIntOrNull() ?: return null
                if (n < 0 || n.toString() != it) return null
                n
            }
            return ReleaseVersion(numbers[0], numbers[1], numbers[2])
        }
    }
}
