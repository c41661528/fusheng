package tw.colin.shengjing;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

import tw.colin.floatlyrics.core.Candidate;
import tw.colin.floatlyrics.core.Http;
import tw.colin.floatlyrics.core.NativeTitleResolver;
import tw.colin.floatlyrics.core.SongMatcher;
import tw.colin.floatlyrics.core.TextNorm;
import tw.colin.floatlyrics.core.TrackInfo;

/**
 * Finds a public address of a song's cover: Discord can only show pictures that are on the web, not the one in the
 * file. Asks the iTunes Search API, and trusts an answer only when the lyrics engine's matcher does — no cover is
 * better than somebody else's.
 */
final class CoverFinder {
    /** Where the answers come from (the network; tests give canned ones). */
    interface Fetcher {
        String get(String url) throws IOException;
    }

    private static final String[][] HEADERS = {{"User-Agent", "Mozilla/5.0 (Android)"}};
    private static final String SEARCH = "https://itunes.apple.com/search?media=music&entity=song&limit=25&country=";
    private static final Pattern RELEASE_KIND = Pattern.compile("(?i)\\s+-\\s+(EP|Single)$");
    /** The longest picture address Discord takes. */
    private static final int MAX_URL = 300;

    private final SongMatcher matcher;
    private final Fetcher fetcher;

    CoverFinder(SongMatcher matcher) {
        this(matcher, new Fetcher() {
            @Override
            public String get(String url) throws IOException {
                return Http.get(url, HEADERS);
            }
        });
    }

    CoverFinder(SongMatcher matcher, Fetcher fetcher) {
        this.matcher = matcher;
        this.fetcher = fetcher;
    }

    /** The cover's https address, or null when there is none to be sure of. Throws when the network fails. */
    String find(TrackInfo t) throws IOException {
        if (TextNorm.cleanArtist(t.artist).isEmpty()) return null;      // an untagged file: only its file name to go by
        List<String[]> queries = t.queries();
        if (queries.isEmpty()) return null;
        String[] q = queries.get(0);
        List<String> artists = TextNorm.splitArtists(q[1]);
        String term = (q[0] + " " + (artists.isEmpty() ? q[1] : artists.get(0))).trim();
        for (String country : storefronts(t)) {
            String body = fetcher.get(SEARCH + country + "&term=" + Http.enc(term));
            Candidate c = pick(matcher.rank(NativeTitleResolver.parse(body), q, t), t.album);
            String url = c == null ? null : artwork(body, c.id);
            if (url != null) return url;
        }
        return null;
    }

    /** The shops write names in their own language: start with the one that writes them like the file does. */
    static String[] storefronts(TrackInfo t) {
        String s = t.title + t.artist + t.album;
        if (TextNorm.kanaCount(s) > 0) return new String[]{"jp", "tw"};
        if (TextNorm.hasCjkOrKana(s)) return new String[]{"tw", "jp"};
        return new String[]{"jp", "us"};
    }

    /** The same recording is often on a single, an album and a best-of, each with its own cover. */
    private static Candidate pick(List<Candidate> ranked, String album) {
        if (ranked.isEmpty()) return null;
        String want = albumName(album);
        if (!want.isEmpty()) for (Candidate c : ranked) if (TextNorm.sim(albumName(c.album), want) >= 0.8) return c;
        return ranked.get(0);
    }

    private static String albumName(String s) {
        return TextNorm.norm(RELEASE_KIND.matcher(s == null ? "" : s.trim()).replaceFirst(""), null);
    }

    private static String artwork(String body, String trackId) {
        try {
            JSONArray all = new JSONObject(body).optJSONArray("results");
            for (int i = 0; all != null && i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o == null || !trackId.equals(String.valueOf(o.optLong("trackId", 0)))) continue;
                String url = o.optString("artworkUrl100", "").replace("/100x100bb.", "/512x512bb.");
                return url.startsWith("https://") && url.length() <= MAX_URL ? url : null;
            }
        } catch (JSONException ignored) {
        }
        return null;
    }
}
