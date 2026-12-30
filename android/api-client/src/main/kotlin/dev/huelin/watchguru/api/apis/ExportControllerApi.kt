package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import okhttp3.ResponseBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ProblemResponse

interface ExportControllerApi {
    /**
     * GET api/v1/me/export
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 429: An export was made less than five minutes ago
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [ResponseBody]
     */
    @GET("api/v1/me/export")
    suspend fun exportMyData(): Response<ResponseBody>

}
