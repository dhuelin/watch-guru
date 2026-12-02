package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.config.TmdbProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Which language the caller wants the catalogue's text in.
 *
 * <p>Read from the standard {@code Accept-Language} header. Both apps send the
 * language their own interface is showing, not the device's first preference:
 * a French phone runs the app in English, because the app has no French, and
 * a French plot summary inside an English screen would be the same mismatch
 * this exists to remove, the other way round.
 *
 * <p>Answers with an ISO 639-1 code, or empty when the canonical text is what
 * the caller should get: no header, a header naming the language the catalogue
 * is stored in, or anything that is not a language. A malformed header never
 * fails a request; it only means English.
 *
 * <p>Only two-letter codes the JDK knows are accepted. Every accepted value is
 * a set of rows per title and a round of provider calls, so the set has to be
 * finite whatever a client sends.
 */
@Component
public class ContentLanguage {

    private static final Set<String> LANGUAGES = Set.of(Locale.getISOLanguages());

    private final String canonical;

    public ContentLanguage(TmdbProperties tmdb) {
        this.canonical = primary(tmdb.defaultLanguage()).orElse("en");
    }

    /** The language the catalogue's own rows are stored in, e.g. {@code en}. */
    public String canonical() {
        return canonical;
    }

    /** The current request's language, if it is one other than the canonical. */
    public Optional<String> ofCurrentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) {
            return Optional.empty();
        }
        return fromHeader(servlet.getRequest().getHeader(HttpHeaders.ACCEPT_LANGUAGE));
    }

    /**
     * An explicit {@code language} query parameter if one was given, otherwise
     * the header. Search, trending and import took the parameter before this
     * existed; the header is what lets every other route follow too.
     */
    public Optional<String> requestedOrCurrent(String requested) {
        if (requested != null && !requested.isBlank()) {
            return primary(requested).filter(code -> !code.equals(canonical));
        }
        return ofCurrentRequest();
    }

    Optional<String> fromHeader(String header) {
        if (header == null || header.isBlank()) {
            return Optional.empty();
        }
        List<Locale.LanguageRange> ranges;
        try {
            ranges = Locale.LanguageRange.parse(header);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        // Already ordered by weight. Only the first counts: falling through to
        // a second preference would pick a language the app is not showing.
        return ranges.stream()
                .map(Locale.LanguageRange::getRange)
                .filter(range -> !range.startsWith("*"))
                .findFirst()
                .flatMap(ContentLanguage::primary)
                .filter(code -> !code.equals(canonical));
    }

    /** The primary subtag of a BCP 47 tag, lower case, if it is a known language. */
    static Optional<String> primary(String tag) {
        if (tag == null) {
            return Optional.empty();
        }
        String language = Locale.forLanguageTag(tag.trim().replace('_', '-')).getLanguage();
        return LANGUAGES.contains(language) ? Optional.of(language) : Optional.empty();
    }
}
