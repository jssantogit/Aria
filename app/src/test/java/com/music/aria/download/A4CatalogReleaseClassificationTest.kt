package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class A4CatalogReleaseClassificationTest {
    private val ref=A4CatalogAcquisitionReference("Track","Artist","Album","Artist",
        180000,2,1,false,"Album","2024",null)

    @Test fun reusesCatalogTaxonomyAndDoesNotInventChildren() {
        val parent=A4CatalogAcquisitionReferences.classified(ref,listOf("pop" to 10))
        assertNotNull(parent.genre)
        assertNull(parent.subgenre)
        val child=A4CatalogAcquisitionReferences.classified(ref,listOf("pop" to 10,"indie pop" to 3))
        assertEquals(parent.genre,child.genre)
        assertEquals("Indie Pop",child.subgenre)
        val unknown=A4CatalogAcquisitionReferences.classified(ref,listOf("unrecognized sample genre" to 2))
        assertNull(unknown.genre)
        assertNull(unknown.subgenre)
    }

    @Test fun sameTitleEditionsDoNotShareTheSamePhysicalDirectory() {
        val dirs=ref.releaseLayout().directories()
        assertEquals(dirs,A4CatalogReleaseFolders.uniqueEditionDirectories(dirs,"edition-one",emptyList()))
        val second=A4CatalogReleaseFolders.uniqueEditionDirectories(dirs,"edition-two",listOf(dirs))
        assertNotEquals(dirs,second)
        assertEquals(dirs.dropLast(1),second.dropLast(1))
        assertTrue(second.last().contains("edition-two"))
    }
}
