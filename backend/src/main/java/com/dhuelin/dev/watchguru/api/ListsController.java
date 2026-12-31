package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ImageUrls;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.catalog.translation.TranslationService;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.social.ContentFilter;
import com.dhuelin.dev.watchguru.tracking.lists.ListStore;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

/**
 * Custom lists (#256): as many as somebody likes, each in their own order,
 * with an optional note per title. Private until the owner shares one; a
 * shared list opens for anybody signed in who has its link.
 */
@RestController
public class ListsController {

    /** Stands for a shared list's name that the word filter keeps from others. */
    private static final String MASKED = "***";

    private final CurrentUserService currentUser;
    private final ListStore store;
    private final CatalogService catalog;
    private final TranslationService translations;
    private final ContentLanguage contentLanguage;
    private final CatalogText text;
    private final ImageUrls images;
    private final ContentFilter filter;

    public ListsController(CurrentUserService currentUser, ListStore store, CatalogService catalog,
                           TranslationService translations, ContentLanguage contentLanguage, CatalogText text,
                           ImageUrls images, ContentFilter filter) {
        this.currentUser = currentUser;
        this.store = store;
        this.catalog = catalog;
        this.translations = translations;
        this.contentLanguage = contentLanguage;
        this.text = text;
        this.images = images;
        this.filter = filter;
    }

    /**
     * The caller's lists, most recently changed first. With {@code titleId},
     * each says whether that title is on it: what "Add to list" shows.
     */
    @GetMapping("/api/v1/me/lists")
    @Operation(operationId = "getLists")
    public List<Responses.ListSummaryResponse> lists(@RequestParam(required = false) Long titleId) {
        return store.lists(currentUser.require().getId(), titleId).stream()
                .map(l -> new Responses.ListSummaryResponse(
                        l.id(), l.name(), l.description(), l.shareToken(), l.itemCount(),
                        l.posterPaths().stream().map(images::poster).toList(),
                        titleId == null ? null : l.containsTitle(),
                        l.updatedAt()))
                .toList();
    }

    @PostMapping("/api/v1/me/lists")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createList")
    public Responses.ListDetailResponse create(@Valid @RequestBody Requests.CreateList request) {
        long userId = currentUser.require().getId();
        if (store.count(userId) >= Requests.ListLimits.MAX_LISTS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Too many lists");
        }
        long id = store.create(userId, request.name().strip(), blankToNull(request.description()), Instant.now());
        return detail(own(userId, id));
    }

    @GetMapping("/api/v1/me/lists/{listId}")
    @Operation(operationId = "getList")
    public Responses.ListDetailResponse get(@PathVariable long listId) {
        return detail(own(currentUser.require().getId(), listId));
    }

    @PatchMapping("/api/v1/me/lists/{listId}")
    @Operation(operationId = "updateList")
    public Responses.ListDetailResponse update(@PathVariable long listId,
                                               @Valid @RequestBody Requests.UpdateList request) {
        long userId = currentUser.require().getId();
        own(userId, listId);
        Instant now = Instant.now();
        if (request.name() != null || request.description() != null) {
            boolean clear = request.description() != null && request.description().isBlank();
            store.rename(listId, request.name() == null ? null : request.name().strip(),
                    clear ? null : blankToNull(request.description()), clear, now);
        }
        if (request.shared() != null) {
            store.share(listId, request.shared(), now);
        }
        return detail(own(userId, listId));
    }

    @DeleteMapping("/api/v1/me/lists/{listId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteList")
    public void delete(@PathVariable long listId) {
        if (!store.delete(currentUser.require().getId(), listId)) {
            throw NotFoundException.of("List", listId);
        }
    }

    /**
     * Puts a title at the end of the list. A title that is on it already
     * stays where it is, with its note, so a double tap or a retry is
     * harmless.
     */
    @PostMapping("/api/v1/me/lists/{listId}/items")
    @Operation(operationId = "addListItem")
    public Responses.ListItemResponse addItem(@PathVariable long listId,
                                              @Valid @RequestBody Requests.AddListItem request) {
        long userId = currentUser.require().getId();
        own(userId, listId);
        long titleId;
        if (request.titleId() != null) {
            if (!store.titleExists(request.titleId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown title");
            }
            titleId = request.titleId();
        } else {
            // Straight from a search result, like adding to the watchlist:
            // the only chance to fetch the title and its name in the
            // caller's language before the list shows it.
            Title title = catalog.importTitle(request.titleType(), request.providerId());
            translations.ensureTitle(title, contentLanguage.ofCurrentRequest());
            titleId = title.getId();
        }
        if (store.itemCount(listId) >= Requests.ListLimits.MAX_ITEMS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The list is full");
        }
        store.add(listId, titleId, blankToNull(request.note()), Instant.now());
        return item(store.item(listId, titleId).orElseThrow(() -> NotFoundException.of("Title", titleId)));
    }

    @PatchMapping("/api/v1/me/lists/{listId}/items/{titleId}")
    @Operation(operationId = "updateListItem")
    public Responses.ListItemResponse updateItem(@PathVariable long listId, @PathVariable long titleId,
                                                 @Valid @RequestBody Requests.UpdateListItem request) {
        own(currentUser.require().getId(), listId);
        if (!store.setNote(listId, titleId, blankToNull(request.note()), Instant.now())) {
            throw NotFoundException.of("Title", titleId);
        }
        return item(store.item(listId, titleId).orElseThrow(() -> NotFoundException.of("Title", titleId)));
    }

    @DeleteMapping("/api/v1/me/lists/{listId}/items/{titleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "removeListItem")
    public void removeItem(@PathVariable long listId, @PathVariable long titleId) {
        own(currentUser.require().getId(), listId);
        if (!store.remove(listId, titleId, Instant.now())) {
            throw NotFoundException.of("Title", titleId);
        }
    }

    /**
     * Puts the list in a new order. The request names every title on the
     * list once; one that no longer matches (another device added or removed
     * something meanwhile) is refused with 409, and the app reloads.
     */
    @PutMapping("/api/v1/me/lists/{listId}/order")
    @Operation(operationId = "reorderList")
    public Responses.ListDetailResponse reorder(@PathVariable long listId,
                                                @Valid @RequestBody Requests.ReorderList request) {
        long userId = currentUser.require().getId();
        own(userId, listId);
        List<Long> ids = request.titleIds();
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A title can be on a list only once");
        }
        if (!store.reorder(listId, ids, Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The list has changed");
        }
        return detail(own(userId, listId));
    }

    /**
     * Somebody's list, opened with the link they shared. Others see only
     * texts that pass the word filter, as everywhere in Friends: a
     * description or note that does not is left out, and a name that does not
     * is masked, so that a word the filter gets wrong does not close the
     * list. The owner sees all of it.
     */
    @GetMapping("/api/v1/lists/shared/{token}")
    @Operation(operationId = "getSharedList")
    public Responses.SharedListResponse shared(@PathVariable String token) {
        long viewerId = currentUser.require().getId();
        ListStore.ListHead head = store.byShareToken(token, viewerId)
                .orElseThrow(() -> new NotFoundException("This list is no longer shared"));
        boolean own = head.userId() == viewerId;
        List<Responses.ListItemResponse> items = items(head.id());
        String name = head.name();
        String description = head.description();
        if (!own) {
            name = filter.allows(name) ? name : MASKED;
            description = shown(description);
            items = items.stream().map(i -> new Responses.ListItemResponse(i.titleId(), i.title(), i.titleType(),
                    i.posterUrl(), i.year(), shown(i.note()), i.addedAt())).toList();
        }
        return new Responses.SharedListResponse(name, description, head.ownerName(),
                head.ownerHandle(), own, items, head.updatedAt());
    }

    /** {@code text} if others may read it, otherwise nothing. */
    private String shown(String text) {
        return filter.allows(text) ? text : null;
    }

    private ListStore.ListHead own(long userId, long listId) {
        return store.head(userId, listId).orElseThrow(() -> NotFoundException.of("List", listId));
    }

    private Responses.ListDetailResponse detail(ListStore.ListHead head) {
        return new Responses.ListDetailResponse(head.id(), head.name(), head.description(), head.shareToken(),
                items(head.id()), head.updatedAt());
    }

    /** Names in the request's language, like the library's. */
    private List<Responses.ListItemResponse> items(long listId) {
        List<ListStore.ListItem> items = store.items(listId);
        text.prefetchTitleIds(items.stream().map(ListStore.ListItem::titleId).toList());
        return items.stream().map(this::item).toList();
    }

    private Responses.ListItemResponse item(ListStore.ListItem i) {
        LocalDate date = i.releaseDate() != null ? i.releaseDate() : i.firstAirDate();
        return new Responses.ListItemResponse(i.titleId(), text.titleName(i.titleId(), i.primaryTitle()),
                i.titleType(), images.poster(i.posterPath()), date == null ? null : date.getYear(),
                i.note(), i.addedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
