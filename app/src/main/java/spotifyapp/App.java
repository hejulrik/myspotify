/*
 * Spotify Saved-Albums Viewer
 *
 * Prerequisites:
 *   1. Create a Spotify app at https://developer.spotify.com/dashboard
 *   2. Add  http://localhost:8888/callback  as a Redirect URI in the app settings.
 *   3. Set the environment variable SPOTIFY_CLIENT_ID to your app's Client ID.
 *
 * Run:
 *   Windows : set SPOTIFY_CLIENT_ID=<id> && gradlew run
 *   Mac/Linux: SPOTIFY_CLIENT_ID=<id> ./gradlew run
 */
package spotifyapp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

public class App {

    private static final String ALBUMS_MODE = "albums";
    private static final String PLAYED_MODE = "played";
    private static final String PLAYED_LIFETIME_MODE = "played-lifetime";
    private static final String IMPORT_LIFETIME_MODE = "import-lifetime";
    private static final String BOTH_MODE = "both";
    private static final Path LIFETIME_STATE_FILE = Path.of("spotify_my_played_tracks_lifetime_state.json");
    private static final Path LIFETIME_OUTPUT_FILE = Path.of("spotify_my_played_tracks_lifetime.txt");
    private static final Path DEFAULT_IMPORT_PATH = Path.of("spotify_streaming_history");
    private static final DateTimeFormatter LEGACY_END_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static void main(String[] args) throws Exception {
        String mode = parseMode(args);

        if (IMPORT_LIFETIME_MODE.equals(mode)) {
            Path importPath = parseImportPath(args);
            importLifetimePlayedTracks(importPath);
            return;
        }

        String clientId = System.getProperty("SPOTIFY_CLIENT_ID");
        if (clientId == null || clientId.isBlank()) clientId = System.getenv("SPOTIFY_CLIENT_ID");
        if (clientId == null || clientId.isBlank()) {
            System.err.println("""
                    ERROR: environment variable SPOTIFY_CLIENT_ID is not set.

                    Steps:
                      1. Go to https://developer.spotify.com/dashboard and create an app.
                      2. In the app settings, add  http://localhost:8888/callback  as a Redirect URI.
                      3. Copy your Client ID and set the variable, then re-run:
                           Windows : set SPOTIFY_CLIENT_ID=<id> && gradlew run
                           Mac/Linux: SPOTIFY_CLIENT_ID=<id> ./gradlew run
                    """);
            System.exit(1);
        }

        // 1. Authenticate – opens browser, captures OAuth2 PKCE callback
        SpotifyAuth auth        = new SpotifyAuth(clientId);
        String      accessToken = auth.authenticate();
        System.out.println("Access token obtained.\n");

        SpotifyClient client = new SpotifyClient(accessToken);

        if (ALBUMS_MODE.equals(mode) || BOTH_MODE.equals(mode)) {
            List<Album> albums = client.getSavedAlbums();
            writeAlbumsReport(albums);
        }

        if (PLAYED_MODE.equals(mode) || BOTH_MODE.equals(mode)) {
            List<PlayedTrack> playedTracks = client.getRecentlyPlayedTracks(5000);
            writePlayedTracksReport(playedTracks);
        }

        if (PLAYED_LIFETIME_MODE.equals(mode)) {
            updateLifetimePlayedTracksReport(client);
        }
    }

    private static void writeAlbumsReport(List<Album> albums) throws IOException {
        Map<String, List<Album>> byArtist = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Album album : albums) {
            for (String artist : album.artistNames()) {
                byArtist.computeIfAbsent(artist, k -> new ArrayList<>()).add(album);
            }
        }

        Path outputFile = Path.of("spotify_artists_and_albums.txt");
        try (BufferedWriter writer = Files.newBufferedWriter(outputFile, StandardCharsets.UTF_8)) {
            String header = String.format("%d saved album(s) across %d artist(s)", albums.size(), byArtist.size());
            writer.write(header);
            writer.newLine();
            writer.write("=".repeat(header.length()));
            writer.newLine();
            writer.newLine();

            for (Map.Entry<String, List<Album>> entry : byArtist.entrySet()) {
                List<Album> artistAlbums = new ArrayList<>(entry.getValue());
                artistAlbums.sort(Comparator.comparing(Album::releaseDate));

                writer.write(String.format("%-50s (%d album(s))", entry.getKey(), artistAlbums.size()));
                writer.newLine();
                writer.write("-".repeat(60));
                writer.newLine();

                for (Album album : artistAlbums) {
                    writer.write(String.format("  %-45s  %s  (%d tracks)",
                            album.name(), album.releaseYear(), album.totalTracks()));
                    writer.newLine();
                }
                writer.newLine();
            }
        }

        System.out.println("Written to: " + outputFile.toAbsolutePath());
    }

    private static void writePlayedTracksReport(List<PlayedTrack> playedTracks) throws IOException {
        Map<String, Integer> playCounts = new HashMap<>();
        Map<String, String> lastPlayed = new HashMap<>();
        Map<String, PlayedTrack> trackDetails = new HashMap<>();

        for (PlayedTrack play : playedTracks) {
            String key = buildTrackKey(play.artist(), play.album(), play.trackName());
            playCounts.merge(key, 1, Integer::sum);
            trackDetails.putIfAbsent(key, play);

            String currentLast = lastPlayed.get(key);
            if (currentLast == null || play.playedAt().compareTo(currentLast) > 0) {
                lastPlayed.put(key, play.playedAt());
            }
        }

        List<String> sortedKeys = new ArrayList<>(trackDetails.keySet());
        sortedKeys.sort(Comparator
                .comparing((String key) -> trackDetails.get(key).artist(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(key -> trackDetails.get(key).album(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(key -> trackDetails.get(key).trackName(), String.CASE_INSENSITIVE_ORDER));

        Path outputFile = Path.of("spotify_my_played_tracks.txt");
        try (BufferedWriter writer = Files.newBufferedWriter(outputFile, StandardCharsets.UTF_8)) {
            String header = String.format("%d played event(s), %d unique track(s)", playedTracks.size(), sortedKeys.size());
            writer.write(header);
            writer.newLine();
            writer.write("=".repeat(header.length()));
            writer.newLine();
            writer.newLine();

            writer.write(String.format("%-30s  %-35s  %-45s  %8s  %s",
                    "Artist", "Album", "Track-name", "Played", "Last-dated-played"));
            writer.newLine();
            writer.write("-".repeat(145));
            writer.newLine();

            for (String key : sortedKeys) {
                PlayedTrack details = trackDetails.get(key);
                writer.write(String.format("%-30s  %-35s  %-45s  %8d, %s",
                        details.artist(),
                        details.album(),
                        details.trackName(),
                        playCounts.get(key),
                        lastPlayed.get(key)));
                writer.newLine();
            }
        }

        System.out.println("Written to: " + outputFile.toAbsolutePath());
    }

    private static void updateLifetimePlayedTracksReport(SpotifyClient client) throws Exception {
        List<PlayedTrack> recentPlays = client.getRecentlyPlayedTracks(5000);
        LifetimeState state = readLifetimeState();

        int addedEvents = 0;
        for (PlayedTrack play : recentPlays) {
            String eventKey = buildApiPlayEventKey(play);
            if (mergePlayIntoLifetimeState(state, play, eventKey)) {
                addedEvents++;
            }
        }

        writeLifetimeState(state);
        writeLifetimePlayedTracksFile(state);

        System.out.printf("Lifetime history updated with %d new play event(s).%n", addedEvents);
        System.out.println("Written to: " + LIFETIME_OUTPUT_FILE.toAbsolutePath());
    }

    private static void importLifetimePlayedTracks(Path importPath) throws Exception {
        if (!Files.exists(importPath)) {
            throw new IllegalArgumentException("Import path does not exist: " + importPath.toAbsolutePath());
        }

        List<Path> jsonFiles = new ArrayList<>();
        if (Files.isRegularFile(importPath) && importPath.toString().toLowerCase(Locale.ROOT).endsWith(".json")) {
            jsonFiles.add(importPath);
        } else if (Files.isDirectory(importPath)) {
            try (var stream = Files.walk(importPath)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .forEach(jsonFiles::add);
            }
        }

        jsonFiles.sort(Comparator.comparing(Path::toString, String.CASE_INSENSITIVE_ORDER));
        if (jsonFiles.isEmpty()) {
            throw new IllegalArgumentException("No .json files found under: " + importPath.toAbsolutePath());
        }

        LifetimeState state = readLifetimeState();
        int addedEvents = 0;
        int scannedEvents = 0;

        for (Path file : jsonFiles) {
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                JsonElement root = JsonParser.parseReader(reader);
                if (!root.isJsonArray()) {
                    continue;
                }

                JsonArray rows = root.getAsJsonArray();
                for (JsonElement rowElement : rows) {
                    if (!rowElement.isJsonObject()) {
                        continue;
                    }

                    JsonObject row = rowElement.getAsJsonObject();
                    PlayedTrack importedPlay = parseImportedPlay(row);
                    if (importedPlay == null) {
                        continue;
                    }

                    scannedEvents++;
                    String eventKey = buildImportPlayEventKey(importedPlay, row);
                    if (mergePlayIntoLifetimeState(state, importedPlay, eventKey)) {
                        addedEvents++;
                    }
                }
            }
        }

        writeLifetimeState(state);
        writeLifetimePlayedTracksFile(state);

        System.out.printf("Import scanned %d event(s), added %d new lifetime event(s).%n", scannedEvents, addedEvents);
        System.out.println("Written to: " + LIFETIME_OUTPUT_FILE.toAbsolutePath());
    }

    private static PlayedTrack parseImportedPlay(JsonObject row) {
        String artist = firstNonBlank(
                getAsString(row, "master_metadata_album_artist_name"),
                getAsString(row, "artistName"),
                "Unknown Artist");

        String album = firstNonBlank(
                getAsString(row, "master_metadata_album_album_name"),
                getAsString(row, "albumName"),
                "Unknown Album");

        String track = firstNonBlank(
                getAsString(row, "master_metadata_track_name"),
                getAsString(row, "trackName"),
                "Unknown Track");

        String playedAt = normalizePlayedAt(
                firstNonBlank(getAsString(row, "ts"), getAsString(row, "endTime"), ""));

        if (playedAt.isBlank()) {
            return null;
        }

        String trackUri = getAsString(row, "spotify_track_uri");
        String trackId = "";
        if (!trackUri.isBlank() && trackUri.startsWith("spotify:track:")) {
            trackId = trackUri.substring("spotify:track:".length());
        }

        return new PlayedTrack(trackId, artist, album, track, playedAt);
    }

    private static boolean mergePlayIntoLifetimeState(LifetimeState state, PlayedTrack play, String eventKey) {
        if (!state.seenEvents.add(eventKey)) {
            return false;
        }

        String trackKey = buildTrackKey(play.artist(), play.album(), play.trackName());
        LifetimeTrackAggregate aggregate = state.tracks.get(trackKey);
        if (aggregate == null) {
            aggregate = new LifetimeTrackAggregate(play.artist(), play.album(), play.trackName(), 0, play.playedAt());
            state.tracks.put(trackKey, aggregate);
        }

        aggregate.playedCount = aggregate.playedCount + 1;
        if (aggregate.lastPlayed == null || play.playedAt().compareTo(aggregate.lastPlayed) > 0) {
            aggregate.lastPlayed = play.playedAt();
        }
        return true;
    }

    private static void writeLifetimePlayedTracksFile(LifetimeState state) throws IOException {
        List<LifetimeTrackAggregate> sortedTracks = new ArrayList<>(state.tracks.values());
        sortedTracks.sort(Comparator
                .comparing((LifetimeTrackAggregate t) -> t.artist, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(t -> t.album, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(t -> t.trackName, String.CASE_INSENSITIVE_ORDER));

        try (BufferedWriter writer = Files.newBufferedWriter(LIFETIME_OUTPUT_FILE, StandardCharsets.UTF_8)) {
            String header = String.format("%d lifetime play event(s), %d unique track(s)",
                    state.seenEvents.size(), sortedTracks.size());
            writer.write(header);
            writer.newLine();
            writer.write("=".repeat(header.length()));
            writer.newLine();
            writer.newLine();

            writer.write(String.format("%-30s  %-35s  %-45s  %8s  %s",
                    "Artist", "Album", "Track-name", "Played", "Last-dated-played"));
            writer.newLine();
            writer.write("-".repeat(145));
            writer.newLine();

            for (LifetimeTrackAggregate track : sortedTracks) {
                writer.write(String.format("%-30s  %-35s  %-45s  %8d, %s",
                        track.artist,
                        track.album,
                        track.trackName,
                        track.playedCount,
                        track.lastPlayed));
                writer.newLine();
            }
        }
    }

    private static LifetimeState readLifetimeState() throws IOException {
        if (!Files.exists(LIFETIME_STATE_FILE)) {
            return new LifetimeState();
        }

        try (BufferedReader reader = Files.newBufferedReader(LIFETIME_STATE_FILE, StandardCharsets.UTF_8)) {
            LifetimeState state = GSON.fromJson(reader, LifetimeState.class);
            if (state == null) {
                return new LifetimeState();
            }
            if (state.seenEvents == null) {
                state.seenEvents = new HashSet<>();
            }
            if (state.tracks == null) {
                state.tracks = new HashMap<>();
            }
            return state;
        }
    }

    private static void writeLifetimeState(LifetimeState state) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(LIFETIME_STATE_FILE, StandardCharsets.UTF_8)) {
            GSON.toJson(state, writer);
        }
    }

    private static String parseMode(String[] args) {
        if (args == null || args.length == 0) {
            return BOTH_MODE;
        }

        String candidate = args[0].trim().toLowerCase(Locale.ROOT);
        if (ALBUMS_MODE.equals(candidate)
                || PLAYED_MODE.equals(candidate)
                || PLAYED_LIFETIME_MODE.equals(candidate)
                || IMPORT_LIFETIME_MODE.equals(candidate)
                || BOTH_MODE.equals(candidate)) {
            return candidate;
        }

        System.err.printf("Unknown mode '%s'. Using '%s'. Valid modes: albums | played | played-lifetime | import-lifetime | both.%n",
                candidate, BOTH_MODE);
        return BOTH_MODE;
    }

    private static Path parseImportPath(String[] args) {
        if (args != null && args.length >= 2 && args[1] != null && !args[1].isBlank()) {
            return Path.of(args[1].trim());
        }
        return DEFAULT_IMPORT_PATH;
    }

    private static String buildTrackKey(String artist, String album, String trackName) {
        return artist + "\u0001" + album + "\u0001" + trackName;
    }

    private static String buildApiPlayEventKey(PlayedTrack play) {
        return "api\u0001" + play.trackId() + "\u0001" + play.playedAt();
    }

    private static String buildImportPlayEventKey(PlayedTrack play, JsonObject row) {
        String msPlayed = firstNonBlank(getAsString(row, "ms_played"), getAsString(row, "msPlayed"), "");
        String fingerprint = play.trackId().isBlank()
                ? play.artist() + "\u0001" + play.album() + "\u0001" + play.trackName()
                : play.trackId();
        return "import\u0001" + fingerprint + "\u0001" + play.playedAt() + "\u0001" + msPlayed;
    }

    private static String getAsString(JsonObject obj, String fieldName) {
        JsonElement element = obj.get(fieldName);
        if (element == null || element.isJsonNull()) {
            return "";
        }
        return element.getAsString();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String normalizePlayedAt(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isBlank()) {
            return "";
        }

        if (trimmed.contains("T")) {
            return trimmed;
        }

        try {
            LocalDateTime dt = LocalDateTime.parse(trimmed, LEGACY_END_TIME_FORMAT);
            return dt.toString();
        } catch (DateTimeParseException ignored) {
            return trimmed;
        }
    }

    private static class LifetimeState {
        Set<String> seenEvents = new HashSet<>();
        Map<String, LifetimeTrackAggregate> tracks = new HashMap<>();
    }

    private static class LifetimeTrackAggregate {
        String artist;
        String album;
        String trackName;
        int playedCount;
        String lastPlayed;

        LifetimeTrackAggregate(String artist, String album, String trackName, int playedCount, String lastPlayed) {
            this.artist = artist;
            this.album = album;
            this.trackName = trackName;
            this.playedCount = playedCount;
            this.lastPlayed = lastPlayed;
        }
    }
}

