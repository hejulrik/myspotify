package spotifyapp;

import java.util.List;

public record Album(
        String id,
        String name,
        String releaseDate,
        int totalTracks,
        List<String> artistNames
) {
    public String releaseYear() {
        return (releaseDate != null && releaseDate.length() >= 4)
                ? releaseDate.substring(0, 4)
                : releaseDate;
    }
}
