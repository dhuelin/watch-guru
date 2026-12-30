package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.CommitImport
import dev.huelin.watchguru.api.models.ImportPreviewResponse
import dev.huelin.watchguru.api.models.ImportResultResponse
import dev.huelin.watchguru.api.models.ImportRowsResponse
import dev.huelin.watchguru.api.models.PreviewImport
import dev.huelin.watchguru.api.models.ProblemResponse

interface ImportControllerApi {
    /**
     * POST api/v1/me/imports
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param commitImport 
     * @return [ImportResultResponse]
     */
    @POST("api/v1/me/imports")
    suspend fun commitImport(@Body commitImport: CommitImport): Response<ImportResultResponse>

    /**
     * POST api/v1/me/imports/preview/{continuation}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param continuation 
     * @return [ImportPreviewResponse]
     */
    @POST("api/v1/me/imports/preview/{continuation}")
    suspend fun continueImportPreview(@Path("continuation") continuation: kotlin.String): Response<ImportPreviewResponse>

    /**
     * GET api/v1/me/imports/preview/{continuation}/rows
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param continuation 
     * @param from 
     * @return [ImportRowsResponse]
     */
    @GET("api/v1/me/imports/preview/{continuation}/rows")
    suspend fun getImportPreviewRows(@Path("continuation") continuation: kotlin.String, @Query("from") from: kotlin.Int): Response<ImportRowsResponse>

    /**
     * POST api/v1/me/imports/preview
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param previewImport 
     * @return [ImportPreviewResponse]
     */
    @POST("api/v1/me/imports/preview")
    suspend fun previewImport(@Body previewImport: PreviewImport): Response<ImportPreviewResponse>

}
