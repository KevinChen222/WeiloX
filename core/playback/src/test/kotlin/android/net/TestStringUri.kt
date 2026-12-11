package android.net

import android.os.Parcel

/** Pure-JVM test helper exposing a non-null [Uri] with a deterministic [toString] representation. */
internal class TestStringUri(private val raw: String) : Uri() {
    override fun toString(): String = raw
    override fun equals(other: Any?): Boolean = other is Uri && raw == other.toString()
    override fun hashCode(): Int = raw.hashCode()
    override fun compareTo(other: Uri): Int = raw.compareTo(other.toString())
    override fun getScheme(): String? = raw.substringBefore("://", "").takeIf { it.isNotEmpty() }
    override fun isHierarchical(): Boolean = true
    override fun isRelative(): Boolean = false
    override fun getEncodedSchemeSpecificPart(): String = raw.substringAfter(':', "")
    override fun getSchemeSpecificPart(): String = getEncodedSchemeSpecificPart()
    override fun getEncodedAuthority(): String? = null
    override fun getAuthority(): String? = null
    override fun getEncodedUserInfo(): String? = null
    override fun getUserInfo(): String? = null
    override fun getHost(): String? = null
    override fun getPort(): Int = -1
    override fun getEncodedPath(): String? = null
    override fun getPath(): String? = null
    override fun getEncodedQuery(): String? = null
    override fun getQuery(): String? = null
    override fun getEncodedFragment(): String? = null
    override fun getFragment(): String? = null
    override fun getPathSegments(): MutableList<String> = mutableListOf()
    override fun getLastPathSegment(): String? = null
    override fun buildUpon(): Builder = throw UnsupportedOperationException()
    override fun writeToParcel(dest: Parcel, flags: Int) = Unit
    override fun describeContents(): Int = 0
}
