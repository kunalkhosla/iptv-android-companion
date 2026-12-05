package com.khouch.tv.ui.search

/** Result sections in display order: Movies, Series, then Live (adults only). */
fun searchModeOrder(kid: Boolean): List<String> =
    if (kid) listOf("movie", "series") else listOf("movie", "series", "live")
