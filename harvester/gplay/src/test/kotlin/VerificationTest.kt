import com.aurora.gplayapi.*
import com.aurora.gplayapi.data.models.PlayResponse
import com.aurora.gplayapi.helpers.AppDetailsHelper
import com.aurora.gplayapi.network.IHttpClient
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class VerificationTest {
    private val pkg = "org.example"
    private val helper = AppDetailsHelper(TestAccount.create())

    private fun checkResponse(code: Int, item: Item? = null): com.google.gson.JsonObject {
        val details = DetailsResponse.newBuilder()
        if (item != null) details.setItem(item)
        val bytes = ResponseWrapper.newBuilder()
            .setPayload(Payload.newBuilder().setDetailsResponse(details)).build().toByteArray()
        val fake = object : IHttpClient by TestAccount.rejectUnexpectedCalls() {
            override fun get(url: String, headers: Map<String, String>, params: Map<String, String>): PlayResponse {
                if (code == 0) throw IOException("offline")
                return PlayResponse(bytes, byteArrayOf(), "", code == 200, code)
            }
        }
        val line = verifyPackage(pkg, helper, fake)
        assertFalse(line.contains('\n'))
        return JsonParser.parseString(line).asJsonObject
    }

    private fun item(id: String, program: Boolean): Item {
        val app = AppDetails.newBuilder().setPackageName(id).setVersionCode(17).setDeveloperName("Dev")
        if (program) app.setTestingProgramInfo(TestingProgramInfo.getDefaultInstance())
        return Item.newBuilder().setId(id).setTitle("Test\nTitle")
            .addImage(Image.newBuilder().setImageType(4).setImageUrl("https://example.invalid/icon"))
            .setDetails(DocumentDetails.newBuilder().setAppDetails(app)).build()
    }

    @Test fun presenceAndAbsenceRequireMatchingDetails() {
        val found = checkResponse(200, item(pkg, true))
        assertEquals("present", found["kind"].asString)
        assertEquals("https://example.invalid/icon", found["icon"].asString)
        assertEquals("Dev", found["developer"].asString)
        assertEquals("Test\nTitle", found["name"].asString)
        assertEquals("noProgram", checkResponse(200, item(pkg, false))["kind"].asString)
        for (invalid in listOf(checkResponse(200, item("com.other", false)), checkResponse(200))) {
            assertEquals("error", invalid["kind"].asString)
            assertEquals("InvalidDetailsException", invalid["error"].asString)
        }
    }

    @Test fun onlyThisRequests404IsMissing() {
        assertEquals("missing", checkResponse(404)["kind"].asString)
        for (code in listOf(0, 401, 403, 429, 503)) {
            val result = checkResponse(code)
            assertEquals("error", result["kind"].asString)
            if (code != 0) assertEquals(code, result["status"].asInt)
        }
    }

    @Test fun restrictionIsTheRawAvailabilityValueWithOrWithoutProgramInfo() {
        // Pin the value used by the harvester to this library, not the enum ordinal.
        assertEquals(1, Constants.Restriction.NOT_RESTRICTED.restriction)
        val restrictions = listOf(
            Constants.Restriction.NOT_RESTRICTED.restriction,
            Constants.Restriction.GEO_RESTRICTED.restriction,
            Constants.Restriction.DEVICE_RESTRICTED.restriction,
            0, -1, 12345,
        )
        for (program in listOf(false, true)) {
            for (value in restrictions) {
                val restricted = item(pkg, program).toBuilder()
                    .setAvailability(Availability.newBuilder().setRestriction(value)).build()
                val line = checkResponse(200, restricted)
                assertEquals(if (program) "present" else "noProgram", line["kind"].asString)
                assertTrue(line.has("restriction"))
                assertTrue(line["restriction"].asJsonPrimitive.isNumber)
                assertEquals(value, line["restriction"].asInt)
            }
        }
    }

    @Test fun absentAvailabilityOrRestrictionHasNoSyntheticValue() {
        for (program in listOf(false, true)) {
            val plain = item(pkg, program)
            val empty = plain.toBuilder().setAvailability(Availability.getDefaultInstance()).build()
            for (response in listOf(plain, empty)) {
                val line = checkResponse(200, response)
                assertEquals(if (program) "present" else "noProgram", line["kind"].asString)
                assertFalse(line.has("restriction"))
            }
        }
        assertFalse(checkResponse(404).has("restriction"))
    }
}
