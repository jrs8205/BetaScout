package org.jarsi.betascout.domain

private val packagePattern = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+""")

fun isPackageName(value: String): Boolean = value.length <= 255 && packagePattern.matches(value)
