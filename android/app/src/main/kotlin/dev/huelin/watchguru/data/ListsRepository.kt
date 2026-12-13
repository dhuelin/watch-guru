package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.ListsControllerApi
import dev.huelin.watchguru.api.models.AddListItem
import dev.huelin.watchguru.api.models.CreateList
import dev.huelin.watchguru.api.models.ListDetailResponse
import dev.huelin.watchguru.api.models.ListItemResponse
import dev.huelin.watchguru.api.models.ListSummaryResponse
import dev.huelin.watchguru.api.models.ReorderList
import dev.huelin.watchguru.api.models.SharedListResponse
import dev.huelin.watchguru.api.models.UpdateList
import dev.huelin.watchguru.api.models.UpdateListItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import retrofit2.Response

/**
 * The user's custom lists (#256): as many as they like, each in their own
 * order, with an optional note per title.
 */
class ListsRepository(
    private val api: ListsControllerApi,
    private val io: CoroutineDispatcher,
) {

    /** Most recently changed first; with a title, each says whether it is on the list. */
    suspend fun lists(containing: Long? = null): ApiResult<List<ListSummaryResponse>> =
        call { api.getLists(containing) }

    suspend fun list(id: Long): ApiResult<ListDetailResponse> = call { api.getList(id) }

    suspend fun create(name: String, description: String?): ApiResult<ListDetailResponse> =
        call { api.createList(CreateList(name = name, description = description)) }

    /** Name and description; an empty description clears it. */
    suspend fun update(id: Long, name: String, description: String): ApiResult<ListDetailResponse> =
        call { api.updateList(id, UpdateList(name = name, description = description)) }

    /** Shares the list by link, or takes the link back for good (#295). */
    suspend fun setShared(id: Long, shared: Boolean): ApiResult<ListDetailResponse> =
        call { api.updateList(id, UpdateList(shared = shared)) }

    /** Somebody's list, opened from the link they shared. */
    suspend fun shared(token: String): ApiResult<SharedListResponse> = call { api.getSharedList(token) }

    suspend fun delete(id: Long): ApiResult<Unit> = call { api.deleteList(id) }

    /** Puts a title at the end; a title already on the list stays where it is. */
    suspend fun add(listId: Long, titleId: Long): ApiResult<ListItemResponse> =
        call { api.addListItem(listId, AddListItem(titleId = titleId)) }

    suspend fun remove(listId: Long, titleId: Long): ApiResult<Unit> =
        call { api.removeListItem(listId, titleId) }

    /** The note on one title; empty clears it. */
    suspend fun setNote(listId: Long, titleId: Long, note: String): ApiResult<ListItemResponse> =
        call { api.updateListItem(listId, titleId, UpdateListItem(note = note)) }

    /** Every title once, in the new order; a 409 means another device changed the list. */
    suspend fun reorder(listId: Long, titleIds: List<Long>): ApiResult<ListDetailResponse> =
        call { api.reorderList(listId, ReorderList(titleIds)) }

    private suspend fun <T> call(block: suspend () -> Response<T>): ApiResult<T> =
        withContext(io) { apiCall(block) }
}
