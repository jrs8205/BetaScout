package org.jarsi.betascout.domain

object BetaLinkBuilder {

    /** The Play Store's own testing page 302-redirects to the shared
     *  "Google system services" program and the direct fetch times out on-device
     *  every time; the alias points straight at the redirect target so the scan
     *  reads the real program in one hop. */
    private const val GOOGLE_SYSTEM_SERVICES_PACKAGE = "com.google.android.gms"

    /** The page the user opens to join or leave — in their own language. */
    fun testingUrl(packageName: String): String =
        "https://play.google.com/apps/testing/${aliased(clean(packageName))}"

    /** The page the status scan fetches. `hl=en` pins the English rendering: the
     *  signed-in account's language preference overrides Accept-Language, and the
     *  parser recognises the full/closed/no-program states by English phrases. */
    fun scrapeUrl(packageName: String): String = "${testingUrl(packageName)}?hl=en"

    private fun aliased(packageName: String): String =
        if (packageName == PLAY_STORE_PACKAGE) GOOGLE_SYSTEM_SERVICES_PACKAGE else packageName

    fun playStoreUri(packageName: String): String =
        "market://details?id=${listingPackage(packageName)}"

    fun playStoreWebUrl(packageName: String): String =
        "https://play.google.com/store/apps/details?id=${listingPackage(packageName)}"

    fun playSearch(words: String, language: String, market: Boolean = false): String {
        require(words.isNotBlank())
        val encoded = java.net.URLEncoder.encode(words.trim(), "UTF-8").replace("+", "%20")
        val params = "q=$encoded&c=apps"
        return if (market) "market://search?$params"
        else "https://play.google.com/store/search?$params&hl=" + java.net.URLEncoder.encode(language, "UTF-8")
    }

    private fun listingPackage(value: String) = value.trim(' ').also { require(isPackageName(it)) }

    private fun clean(packageName: String): String {
        val trimmed = packageName.trim()
        require(trimmed.isNotEmpty()) { "packageName must not be blank" }
        return trimmed
    }
}
