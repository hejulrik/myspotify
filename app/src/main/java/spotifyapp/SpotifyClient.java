package spotifyapp;

import com.google.gson.*;

import java.net.URI;
import java.net.http.*;
import java.util.*;

/**
 * Fetches saved albums from the Spotify Web API with automatic pagination.
 */
public class SpotifyClient {

    private static final String API_BASE   = "https://api.spotify.com/v1";
    private static final int    PAGE_LIMIT = 50;

    private final String     accessToken;
    private final HttpClient httpClient;

    public SpotifyClient(String accessToken) {
        this.accessToken = accessToken;
        this.httpClient  = HttpClient.newHttpClient();
    }

    /**
     * Returns all albums saved in the current user's library.
     * Handles pagination automatically.
     */
    public List<Album> getSavedAlbums() throws Exception {
        List<Album> albums = new ArrayList<>();
        String url = API_BASE + "/me/albums?limit=" + PAGE_LIMIT + "&offset=0";
        int total  = -1;

        while (url != null) {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Authorization", "Bearer " + accessToken)
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new RuntimeException("Spotify API error " + response.statusCode() + ": " + response.body());
            }

            JsonObject page = JsonParser.parseString(response.body()).getAsJsonObject();

            if (total < 0) {
                total = page.get("total").getAsInt();
                System.out.println("Total saved albums: " + total);
            }

            JsonArray items = page.getAsJsonArray("items");
            for (JsonElement item : items) {
                JsonObject albumObj = item.getAsJsonObject().getAsJsonObject("album");

                String       id          = albumObj.get("id").getAsString();
                String       name        = albumObj.get("name").getAsString();
                String       releaseDate = albumObj.get("release_date").getAsString();
                int          totalTracks = albumObj.get("total_tracks").getAsInt();

                List<String> artistNames = new ArrayList<>();
                for (JsonElement artistEl : albumObj.getAsJsonArray("artists")) {
                    artistNames.add(artistEl.getAsJsonObject().get("name").getAsString());
                }

                albums.add(new Album(id, name, releaseDate, totalTracks, List.copyOf(artistNames)));
            }

            System.out.printf("  Fetched %d / %d ...%n", albums.size(), total);

            JsonElement next = page.get("next");
            url = (next != null && !next.isJsonNull()) ? next.getAsString() : null;
        }

        return albums;
    }

    /**
     * Returns recently played track events for the current user.
     * Spotify may limit historical depth; this method pages backward with cursor timestamps.
     */
    public List<PlayedTrack> getRecentlyPlayedTracks(int maxPlays) throws Exception {
        List<PlayedTrack> plays = new ArrayList<>();
        Long beforeCursor = null;

        while (plays.size() < maxPlays) {
            String url = API_BASE + "/me/player/recently-played?limit=" + PAGE_LIMIT;
            if (beforeCursor != null) {
                url += "&before=" + beforeCursor;
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Authorization", "Bearer " + accessToken)
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new RuntimeException("Spotify API error " + response.statusCode() + ": " + response.body());
            }

            JsonObject page = JsonParser.parseString(response.body()).getAsJsonObject();
            JsonArray items = page.getAsJsonArray("items");
            if (items == null || items.isEmpty()) {
                break;
            }

            for (JsonElement itemEl : items) {
                if (plays.size() >= maxPlays) {
                    break;
                }

                JsonObject item = itemEl.getAsJsonObject();
                JsonObject track = item.getAsJsonObject("track");
                if (track == null || track.isJsonNull()) {
                    continue;
                }

                String trackId = track.get("id") != null && !track.get("id").isJsonNull()
                        ? track.get("id").getAsString()
                        : "";

                String artist = "Unknown Artist";
                JsonArray artists = track.getAsJsonArray("artists");
                if (artists != null && !artists.isEmpty()) {
                    artist = artists.get(0).getAsJsonObject().get("name").getAsString();
                }

                String album = "Unknown Album";
                JsonObject albumObj = track.getAsJsonObject("album");
                if (albumObj != null && albumObj.get("name") != null && !albumObj.get("name").isJsonNull()) {
                    album = albumObj.get("name").getAsString();
                }

                String trackName = "Unknown Track";
                if (track.get("name") != null && !track.get("name").isJsonNull()) {
                    trackName = track.get("name").getAsString();
                }

                String playedAt = item.get("played_at") != null && !item.get("played_at").isJsonNull()
                        ? item.get("played_at").getAsString()
                        : "";

                plays.add(new PlayedTrack(trackId, artist, album, trackName, playedAt));
            }

            JsonObject cursors = page.getAsJsonObject("cursors");
            if (cursors == null || cursors.get("before") == null || cursors.get("before").isJsonNull()) {
                break;
            }

            beforeCursor = cursors.get("before").getAsLong() - 1;
            if (beforeCursor <= 0) {
                break;
            }

            System.out.printf("  Fetched %d played track event(s)...%n", plays.size());
        }

        return plays;
    }
}
