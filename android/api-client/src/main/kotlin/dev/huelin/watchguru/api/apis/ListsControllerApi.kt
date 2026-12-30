package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.AddListItem
import dev.huelin.watchguru.api.models.CreateList
import dev.huelin.watchguru.api.models.ListDetailResponse
import dev.huelin.watchguru.api.models.ListItemResponse
import dev.huelin.watchguru.api.models.ListSummaryResponse
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.ReorderList
import dev.huelin.watchguru.api.models.SharedListResponse
import dev.huelin.watchguru.api.models.UpdateList
import dev.huelin.watchguru.api.models.UpdateListItem

interface ListsControllerApi {
    /**
     * POST api/v1/me/lists/{listId}/items
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @param addListItem 
     * @return [ListItemResponse]
     */
    @POST("api/v1/me/lists/{listId}/items")
    suspend fun addListItem(@Path("listId") listId: kotlin.Long, @Body addListItem: AddListItem): Response<ListItemResponse>

    /**
     * POST api/v1/me/lists
     * 
     * 
     * Responses:
     *  - 201: Created
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param createList 
     * @return [ListDetailResponse]
     */
    @POST("api/v1/me/lists")
    suspend fun createList(@Body createList: CreateList): Response<ListDetailResponse>

    /**
     * DELETE api/v1/me/lists/{listId}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @return [Unit]
     */
    @DELETE("api/v1/me/lists/{listId}")
    suspend fun deleteList(@Path("listId") listId: kotlin.Long): Response<Unit>

    /**
     * GET api/v1/me/lists/{listId}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @return [ListDetailResponse]
     */
    @GET("api/v1/me/lists/{listId}")
    suspend fun getList(@Path("listId") listId: kotlin.Long): Response<ListDetailResponse>

    /**
     * GET api/v1/me/lists
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleId  (optional)
     * @return [kotlin.collections.List<ListSummaryResponse>]
     */
    @GET("api/v1/me/lists")
    suspend fun getLists(@Query("titleId") titleId: kotlin.Long? = null): Response<kotlin.collections.List<ListSummaryResponse>>

    /**
     * GET api/v1/lists/shared/{token}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param token 
     * @return [SharedListResponse]
     */
    @GET("api/v1/lists/shared/{token}")
    suspend fun getSharedList(@Path("token") token: kotlin.String): Response<SharedListResponse>

    /**
     * DELETE api/v1/me/lists/{listId}/items/{titleId}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @param titleId 
     * @return [Unit]
     */
    @DELETE("api/v1/me/lists/{listId}/items/{titleId}")
    suspend fun removeListItem(@Path("listId") listId: kotlin.Long, @Path("titleId") titleId: kotlin.Long): Response<Unit>

    /**
     * PUT api/v1/me/lists/{listId}/order
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @param reorderList 
     * @return [ListDetailResponse]
     */
    @PUT("api/v1/me/lists/{listId}/order")
    suspend fun reorderList(@Path("listId") listId: kotlin.Long, @Body reorderList: ReorderList): Response<ListDetailResponse>

    /**
     * PATCH api/v1/me/lists/{listId}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @param updateList 
     * @return [ListDetailResponse]
     */
    @PATCH("api/v1/me/lists/{listId}")
    suspend fun updateList(@Path("listId") listId: kotlin.Long, @Body updateList: UpdateList): Response<ListDetailResponse>

    /**
     * PATCH api/v1/me/lists/{listId}/items/{titleId}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param listId 
     * @param titleId 
     * @param updateListItem 
     * @return [ListItemResponse]
     */
    @PATCH("api/v1/me/lists/{listId}/items/{titleId}")
    suspend fun updateListItem(@Path("listId") listId: kotlin.Long, @Path("titleId") titleId: kotlin.Long, @Body updateListItem: UpdateListItem): Response<ListItemResponse>

}
