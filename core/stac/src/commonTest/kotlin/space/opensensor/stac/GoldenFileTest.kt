package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.data.history.footer
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.model.BoardTemplate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The app reads each golden Parquet file of stac-opensensor, written by the spec's own writer, and gives
 * the Item beside it. The bytes are the same on both sides, so the size, the checksum and the statistics
 * of every column are compared too, unlike in [ProfileExampleTest]. The values are synthetic.
 */
class GoldenFileTest {
    @Test
    fun theCrowPanelFileGivesItsItem() = assertGolden("elecrow-crowpanel-epaper-42/data_0900")

    @Test
    fun theCoreS3FileGivesItsItem() = assertGolden("m5stack-cores3/data_1300")

    @Test
    fun theWaveshareFileGivesItsItem() = assertGolden("waveshare-esp32-s3-sim7670g/data_0815")

    private fun assertGolden(name: String) {
        val bytes = stacFile("${SPEC}fixtures/golden/$name.parquet")
        val expected = Json.parseToJsonElement(stacFile("${SPEC}fixtures/golden/$name.json").decodeToString()).jsonObject
        val fileName = name.substringAfter('/') + ".parquet"
        val file = ParquetFile.open(ByteArrayReader(bytes), fileName)
        val footerText = assertNotNull(file.metadata.keyValueMetadata["opensensor"], "$name has no footer")
        val footer = assertNotNull(file.metadata.footer)
        val templatePath = stacTemplatePath(Json.parseToJsonElement(footerText).jsonObject)
        val template = BoardTemplate.parse(stacFile(SPEC + templatePath).decodeToString(), footer.templateSha256)

        val item = assertIs<FileItemResult.Item>(FileItems.build(fileName, ByteArrayReader(bytes), footer, template, PUBLISHED_RES, h3))
        val phone = Json.parseToJsonElement(item.json).jsonObject
        assertEquals(expected["id"]!!.jsonPrimitive.content, item.id)
        val at = CanonicalJson.difference(expected, phone)
        assertNull(at, "$name differs at $at\n$phone\nfrom the golden Item\n$expected")
        assertEquals(columnsOf(expected), file.leaves.map { it.name }.filter { it in columnsOf(expected) }, "$name, columns in file order")
    }

    private fun columnsOf(item: JsonObject): List<String> =
        item["assets"]!!.jsonObject["data"]!!.jsonObject["table:columns"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
}
