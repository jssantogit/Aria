package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class A4CatalogStorageLayoutTest {
    private val ep=A4CatalogStorageLayout.Release("Pop","K-Pop","ILLIT","EP","SUPER REAL ME",false)

    @Test fun usesCatalogSlotNotDownloadOrderOrPeerName() {
        val p=A4CatalogStorageLayout.plan(ep,"Magnetic",2,1,"MP3")
        assertEquals("02 - Magnetic.mp3",p.fileName)
        assertEquals("Music/Aria/Pop/K-Pop/ILLIT/EPs/SUPER REAL ME/",p.relativePath("Music/Aria/"))
        assertEquals("Magnetic.flac",A4CatalogStorageLayout.plan(ep,"Magnetic",null,null,"flac").fileName)
        assertEquals("02 - Magnetic (Live).flac",A4CatalogStorageLayout.plan(ep,
            "Magnetic (Live)",2,1,"flac").fileName)
    }

    @Test fun multiDiscAndUnknownClassificationAreExplicit() {
        val p=A4CatalogStorageLayout.plan(ep.copy(genre=null,subgenre=null,multiDisc=true),
            "Magnetic",1,2,"wav")
        assertEquals(listOf("Sem gênero","Sem subgênero","ILLIT","EPs","SUPER REAL ME","Disco 2"),p.directories)
        assertEquals("01 - Magnetic.wav",p.fileName)
    }

    @Test fun unsafeSegmentsAreSanitizedWithoutCollapsingDifferentNames() {
        val a=A4CatalogStorageLayout.segment("../A/B","Fallback")
        val b=A4CatalogStorageLayout.segment("../A\\B","Fallback")
        assertNotEquals(a,b)
        assertTrue(A4CatalogStorageLayout.validSegment(a))
        assertTrue(A4CatalogStorageLayout.validSegment(A4CatalogStorageLayout.segment("CON","Fallback")))
        val long=A4CatalogStorageLayout.segment("音".repeat(100),"Fallback")
        assertTrue(A4CatalogStorageLayout.validSegment(long))
        assertFalse(A4CatalogStorageLayout.validSegment(".."))
        assertFalse(A4CatalogStorageLayout.validSegment("x/y"))
        assertThrows(IllegalArgumentException::class.java) {
            A4CatalogStorageLayout.Plan(listOf(".."),"01 - Magnetic.mp3")
        }
        assertThrows(IllegalArgumentException::class.java) {
            A4CatalogStorageLayout.plan(ep,"Magnetic",2,1,"exe")
        }
    }

    @Test fun differentCatalogEditionsWithTheSameDisplayPathReceiveDistinctFolders() {
        val firstId = "11111111-1111-4111-8111-111111111111"
        val secondId = "22222222-2222-4222-8222-222222222222"
        val base = ep.directories()
        val first = A4CatalogReleaseFolders.uniqueEditionDirectories(base, firstId, emptyList())
        val second = A4CatalogReleaseFolders.uniqueEditionDirectories(base, secondId, listOf(first))
        assertEquals(base, first)
        assertNotEquals(first, second)
        assertEquals(first.dropLast(1), second.dropLast(1))
        assertTrue(second.last().contains(secondId))
        assertTrue(second.all(A4CatalogStorageLayout::validSegment))
    }
}
