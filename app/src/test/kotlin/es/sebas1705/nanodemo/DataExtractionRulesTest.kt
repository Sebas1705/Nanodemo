package es.sebas1705.nanodemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DataExtractionRulesTest {
    @Test
    fun `RAG documents are excluded from both transfer modes`() {
        val rules = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/data_extraction_rules.xml")).documentElement

        for (mode in listOf("cloud-backup", "device-transfer")) {
            val sections = rules.getElementsByTagName(mode)
            assertEquals(1, sections.length)
            val exclusions = (sections.item(0) as Element).getElementsByTagName("exclude")
            assertTrue("$mode must exclude filesDir/rag", (0 until exclusions.length).any {
                val exclude = exclusions.item(it) as Element
                exclude.getAttribute("domain") == "file" && exclude.getAttribute("path") == "rag"
            })
        }
    }
}
