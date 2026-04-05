package spotifyapp;

public record PlayedTrack(
        String trackId,
        String artist,
        String album,
        String trackName,
        String playedAt
) {
}
