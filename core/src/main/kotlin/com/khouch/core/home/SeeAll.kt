package com.khouch.core.home

import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.Stream

/** A rail tile as a grid entry: the same poster the rail shows. */
fun HomeItem.toStream() = Stream(
    id = id,
    name = name,
    icon = poster ?: icon,
    year = year,
    rating = rating,
    container = container,
    tags = tags,
    isSeriesGroup = isSeriesGroup,
)

/** "See all": the rail's tiles first, in rail order, then the rest of [all] (panel categories). */
fun seeAllItems(rail: List<HomeItem>, all: List<Stream> = emptyList()): List<Stream> =
    (rail.map { it.toStream() } + all).distinctBy { it.id }
