package com.khouch.tv.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HomeRailJsonTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun parsesServerRailsWithNullableCategoryAndProgress() {
        val payload = """
        {"mode":"movie","ready":true,"future_field":1,"hero":[],"rails":[
          {"title":"Continue Watching","total":2,"items":[
            {"id":101,"name":"A","poster":"https://image.tmdb.org/t/p/w154/a.jpg","progress":{"p":1234.5,"d":6000},"extra":"x"},
            {"id":102,"name":"B","progress":{"p":42,"d":null}}]},
          {"title":"Recently Watched","category_id":"__recents","total":1,"items":[{"id":103,"name":"C"}]},
          {"title":"Tonight's pick","category_id":"__rail-continue-watching","total":1,"items":[{"id":9007199254740991,"name":"D"}]}
        ]}
        """.trimIndent()
        val r = json.decodeFromString(HomeResponse.serializer(), payload)
        assertEquals(3, r.rails.size)
        assertNull(r.rails[0].categoryId)
        assertEquals("__recents", r.rails[1].categoryId)
        assertEquals("__rail-continue-watching", r.rails[2].categoryId)
        val a = r.rails[0].items[0]
        assertEquals(1234.5, a.progress!!.p, 0.001)
        assertEquals(6000.0, a.progress!!.d!!, 0.001)
        assertNull(r.rails[0].items[1].progress!!.d)
        assertNull(r.rails[1].items[0].progress)
        assertNotNull(r.rails[2].items[0].id)
        assertEquals(9007199254740991L, r.rails[2].items[0].id)
    }
}
