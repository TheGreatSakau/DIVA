package com.streamvault.tv.scanner;

import com.streamvault.tv.models.Movie;
import com.streamvault.tv.models.MovieSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MovieCategorizer {

    public static void enrichMovie(Movie movie) {
        if (movie == null) return;
        String t = movie.getTitle().toLowerCase(Locale.ROOT);
        String f = (movie.getOriginalFileName() != null ? movie.getOriginalFileName() : "").toLowerCase(Locale.ROOT);
        String combined = t + " " + f;

        // Helper: ONLY fill fallback language when neither MKV FlagOriginal nor TMDB provided one
        boolean hasKnownLang = movie.getRawLanguage() != null && !movie.getRawLanguage().trim().isEmpty();
        boolean isIndianLang = hasKnownLang && (
                "Tamil".equalsIgnoreCase(movie.getRawLanguage())
                || "Malayalam".equalsIgnoreCase(movie.getRawLanguage())
                || "Kannada".equalsIgnoreCase(movie.getRawLanguage())
                || "Telugu".equalsIgnoreCase(movie.getRawLanguage())
                || "Hindi".equalsIgnoreCase(movie.getRawLanguage()));

        // 1. MCU Franchise & Marvel Studios
        if (combined.contains("captain america") || combined.contains("iron man") || combined.contains("thor")
                || combined.contains("guardians of the galaxy") || combined.contains("incredible hulk")
                || combined.contains("avengers") || combined.contains("ant-man") || combined.contains("black panther")
                || combined.contains("spider-man") || combined.contains("doctor strange") || combined.contains("black widow")
                || combined.contains("shang-chi") || combined.contains("eternals") || combined.contains("marvel")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Marvel Studios");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("Marvel Cinematic Universe");
            if (!movie.getGenres().contains("Action")) movie.setGenres("Action • Adventure • Sci-Fi");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 2. X-Men Universe & 20th Century Fox
        if (combined.contains("x-men") || combined.contains("wolverine") || combined.contains("deadpool")
                || combined.contains("dark phoenix") || combined.contains("days of future past") || combined.contains("first class")
                || combined.contains("apocalypse")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("20th Century Studios");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("X-Men Universe");
            if (!movie.getGenres().contains("Action")) movie.setGenres("Action • Sci-Fi • Adventure");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 3. DC Extended Universe (never hijack non-English/Indian movies titled "DC")
        if (combined.contains("batman") || combined.contains("superman") || combined.contains("justice league")
                || combined.contains("wonder woman") || combined.contains("aquaman") || combined.contains("flash")
                || combined.contains("joker") || (!isIndianLang && combined.matches(".*\\bdc\\b.*") && combined.contains("comics"))) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Warner Bros. Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("DC Extended Universe");
            if (!movie.getGenres().contains("Action")) movie.setGenres("Action • Adventure • Fantasy");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 4. Harry Potter / Wizarding World
        if (combined.contains("harry potter") || combined.contains("fantastic beasts")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Warner Bros. Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("Harry Potter");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 5. John Wick
        if (combined.contains("john wick")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Lionsgate");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("John Wick");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 6. Fast & Furious
        if (combined.contains("fast and furious") || combined.contains("fast & furious") || combined.contains("furious 7")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Universal Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("Fast & Furious");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 7. Mission Impossible
        if (combined.contains("mission impossible") || combined.contains("mission: impossible") || combined.contains("fallout") || combined.contains("dead reckoning")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Paramount Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("Mission Impossible");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 8. Jurassic Park
        if (combined.contains("jurassic park") || combined.contains("jurassic world")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Universal Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("Jurassic Park");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 9. Specific Classics & Blockbusters
        if (combined.contains("oppenheimer") || combined.contains("interstellar") || combined.contains("inception")
                || combined.contains("dunkirk") || combined.contains("tenet") || combined.contains("prestige")
                || combined.contains("memento")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Warner Bros. Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("Christopher Nolan Collection");
            if (combined.contains("oppenheimer")) {
                if (!movie.getGenres().contains("History")) movie.setGenres("Biography • Drama • History • War");
                if (!hasKnownLang) movie.setLanguage("English");
                if (movie.getRating() <= 0) movie.setRating(8.4);
            }
        } else if (combined.contains("fight club")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("20th Century Studios");
            if (!movie.getGenres().contains("Drama")) movie.setGenres("Drama • Thriller • Crime");
            if (!hasKnownLang) movie.setLanguage("English");
            if (movie.getRating() <= 0) movie.setRating(8.4);
        } else if (combined.contains("scarface")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Universal Pictures");
            if (!movie.getGenres().contains("Crime")) movie.setGenres("Crime • Drama • Gangster");
            if (!hasKnownLang) movie.setLanguage("English");
            if (movie.getRating() <= 0) movie.setRating(8.2);
        } else if (combined.contains("troy")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Warner Bros. Pictures");
            if (!movie.getGenres().contains("War")) movie.setGenres("History • War • Action • Drama");
            if (!hasKnownLang) movie.setLanguage("English");
            if (movie.getRating() <= 0) movie.setRating(7.3);
        } else if (combined.contains("scorpion king")) {
            if (movie.getStudio().isEmpty()) movie.setStudio("Universal Pictures");
            if (movie.getCollectionName().isEmpty()) movie.setCollectionName("The Mummy Universe");
            if (!movie.getGenres().contains("Action")) movie.setGenres("Action • Adventure • Fantasy");
            if (!hasKnownLang) movie.setLanguage("English");
        }

        // 10. Regional Indian Fallback Languages (ONLY when TMDB / MKV did NOT already specify original language!)
        if (!hasKnownLang) {
            if (combined.contains("kantara") || combined.contains("mungaru male")) {
                movie.setLanguage("Kannada");
                if (movie.getStudio().isEmpty()) movie.setStudio("Hombale Films");
            } else if (combined.contains("jailer") || combined.contains("sardar") || combined.contains("baththa")) {
                movie.setLanguage("Tamil");
            } else if (combined.contains("dhurandhar") || combined.contains("dil ek mandir") || combined.contains("bandar")) {
                movie.setLanguage("Hindi");
            } else if (combined.contains("pyaar prema") || combined.contains("kanakaraju")) {
                movie.setLanguage("Telugu");
            } else if (combined.contains("unmadham") || combined.contains("dhoomakethu")) {
                movie.setLanguage("Malayalam");
            }
        }
    }

    public static List<MovieSection> generateMovieSections(List<Movie> allMovies) {
        List<MovieSection> sections = new ArrayList<>();
        if (allMovies == null || allMovies.isEmpty()) return sections;

        // 1. Enrich metadata for all movies
        for (Movie m : allMovies) {
            enrichMovie(m);
        }

        // SECTION 1: Trending & Spotlight Movies
        List<Movie> trending = new ArrayList<>(allMovies);
        Collections.sort(trending, (a, b) -> Double.compare(b.getRating(), a.getRating()));
        addSectionIfNotEmpty(sections, "trending", "Trending Movies", "Top trending across DIVA", "FEATURED", dedupeList(trending.subList(0, Math.min(trending.size(), 12))));

        // SECTION 2: Top Rated Movies (Rating >= 7.5 or highest rating)
        List<Movie> topRated = new ArrayList<>();
        for (Movie m : trending) {
            if (m.getRating() >= 7.2) {
                topRated.add(m);
            }
        }
        if (topRated.isEmpty() && trending.size() > 0) {
            topRated.addAll(trending.subList(0, Math.min(trending.size(), 8)));
        }
        addSectionIfNotEmpty(sections, "top_rated", "Top Rated Movies", "Masterpieces rated by critics and viewers", "RATING", dedupeList(topRated));

        // SECTION 3: Recently Added
        List<Movie> recent = new ArrayList<>(allMovies);
        Collections.sort(recent, (a, b) -> Long.compare(b.getId(), a.getId()));
        addSectionIfNotEmpty(sections, "recently_added", "Recently Added", "Latest additions to your personal library", "FEATURED", dedupeList(recent.subList(0, Math.min(recent.size(), 12))));

        // TV Shows Shelf (if library contains TV series like Breaking Bad)
        List<Movie> tvShows = new ArrayList<>();
        for (Movie m : allMovies) {
            if (m.isTvShow() || "TV Shows".equalsIgnoreCase(m.getCategory())) {
                tvShows.add(m);
            }
        }
        if (!tvShows.isEmpty()) {
            addSectionIfNotEmpty(sections, "tv_shows", "TV Shows & Series", "Complete seasons & episodes", "FEATURED", dedupeList(tvShows));
        }

        // SECTION 4: Movie Franchises & Cinematic Universes
        Map<String, List<Movie>> franchiseMap = new LinkedHashMap<>();
        for (Movie m : allMovies) {
            String col = m.getCollectionName();
            if (col != null && !col.trim().isEmpty()) {
                if (!franchiseMap.containsKey(col)) {
                    franchiseMap.put(col, new ArrayList<>());
                }
                franchiseMap.get(col).add(m);
            }
        }
        for (Map.Entry<String, List<Movie>> entry : franchiseMap.entrySet()) {
            if (entry.getValue().size() >= 1) {
                String fName = entry.getKey();
                String sub = "The complete " + fName + " experience";
                addSectionIfNotEmpty(sections, "franchise_" + fName.toLowerCase(Locale.ROOT).replaceAll("\\s+", "_"), fName, sub, "FRANCHISE", dedupeList(entry.getValue()));
            }
        }

        // SECTION 5: Production Houses & Studios
        String[] targetStudios = {
                "Marvel Studios", "Universal Pictures", "Warner Bros. Pictures", "20th Century Studios",
                "Paramount Pictures", "Sony Pictures", "Pixar", "DreamWorks", "A24", "Legendary Entertainment",
                "Hombale Films", "Sun Pictures"
        };
        for (String studio : targetStudios) {
            List<Movie> studioMovies = filterByStudio(allMovies, studio);
            if (!studioMovies.isEmpty()) {
                addSectionIfNotEmpty(sections, "studio_" + studio.toLowerCase(Locale.ROOT).replaceAll("\\s+", "_"), studio, "Exclusive titles from " + studio, "STUDIO", dedupeList(studioMovies));
            }
        }

        // Other dynamic studios with 2+ movies
        Map<String, List<Movie>> otherStudios = new LinkedHashMap<>();
        for (Movie m : allMovies) {
            String st = m.getStudio();
            if (st != null && !st.trim().isEmpty() && !isStandardStudio(st, targetStudios)) {
                if (!otherStudios.containsKey(st)) otherStudios.put(st, new ArrayList<>());
                otherStudios.get(st).add(m);
            }
        }
        for (Map.Entry<String, List<Movie>> entry : otherStudios.entrySet()) {
            if (entry.getValue().size() >= 2) {
                addSectionIfNotEmpty(sections, "studio_" + entry.getKey().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_"), entry.getKey(), "Productions by " + entry.getKey(), "STUDIO", dedupeList(entry.getValue()));
            }
        }

        // SECTION 6: Language-Based Collections
        String[] languages = {
                "Kannada", "Tamil", "Hindi", "Telugu", "Malayalam",
                "English", "Japanese", "Korean", "Chinese", "Spanish", "French", "German"
        };
        for (String lang : languages) {
            List<Movie> langMovies = filterByLanguage(allMovies, lang);
            if (!langMovies.isEmpty()) {
                String title = lang + (lang.equals("English") ? " Blockbusters" : " Cinema");
                String sub = "Best of " + lang + " movies";
                addSectionIfNotEmpty(sections, "lang_" + lang.toLowerCase(Locale.ROOT), title, sub, "LANGUAGE", dedupeList(langMovies));
            }
        }

        // SECTION 7: Smart Movie Categorization (Genres)
        addGenreSection(sections, allMovies, "Action & Adventure", "Adrenaline-fueled thrills and epic quests", "Action", "Adventure");
        addGenreSection(sections, allMovies, "Sci-Fi & Fantasy", "Otherworldly journeys and futuristic wonders", "Sci-Fi", "Science Fiction", "Fantasy");
        addGenreSection(sections, allMovies, "Thriller & Mystery", "Edge-of-your-seat suspense and unsolved enigmas", "Thriller", "Mystery", "Suspense");
        addGenreSection(sections, allMovies, "Crime & Gangster", "Heists, underworlds, and law enforcement", "Crime", "Gangster", "Mafia");
        addGenreSection(sections, allMovies, "War & History", "Historic battles and monumental true stories", "War", "History", "Biography");
        addGenreSection(sections, allMovies, "Horror", "Chilling tales and terrifying horrors", "Horror");
        addGenreSection(sections, allMovies, "Comedy", "Laughter, satire, and feel-good stories", "Comedy");
        addGenreSection(sections, allMovies, "Romance & Drama", "Heartfelt emotions, love, and human drama", "Romance", "Drama");
        addGenreSection(sections, allMovies, "Animation", "Animated adventures for all ages", "Animation", "Anime");
        addGenreSection(sections, allMovies, "Documentary", "Fascinating real-world perspectives", "Documentary");

        // SECTION 8: Hidden Gems
        List<Movie> gems = new ArrayList<>();
        for (Movie m : allMovies) {
            if (m.getRating() >= 6.8 && m.getRating() <= 8.0) {
                gems.add(m);
            }
        }
        if (gems.size() >= 2) {
            addSectionIfNotEmpty(sections, "hidden_gems", "Hidden Gems", "Underrated cinema worth discovering", "FEATURED", dedupeList(gems));
        }

        return sections;
    }

    /**
     * Generates clean Categories & Collections rows for the MORE tab:
     * Genres -> TV Shows -> Franchises & Collections -> Language Cinema -> Studios -> All Movies.
     */
    public static List<MovieSection> generateCategoriesAndCollections(List<Movie> allMovies) {
        List<MovieSection> sections = new ArrayList<>();
        if (allMovies == null || allMovies.isEmpty()) return sections;

        // Enrich metadata and sort base list by rating descending so every category surfaces top picks first
        List<Movie> sortedByRating = new ArrayList<>(allMovies);
        for (Movie m : sortedByRating) {
            enrichMovie(m);
        }
        Collections.sort(sortedByRating, (a, b) -> Double.compare(b.getRating(), a.getRating()));

        // 1. TV Shows & Series (featured prominently right below Trending on Home when present)
        List<Movie> tvShows = new ArrayList<>();
        for (Movie m : sortedByRating) {
            if (m.isTvShow() || "TV Shows".equalsIgnoreCase(m.getCategory())) {
                tvShows.add(m);
            }
        }
        if (!tvShows.isEmpty()) {
            addSectionIfNotEmpty(sections, "tv_shows", "TV Shows & Series", "Complete seasons & episodes", "SHOWS", dedupeList(tvShows));
        }

        // 2. Core Genre Categories
        addGenreSection(sections, sortedByRating, "Action & Adventure", "Adrenaline-fueled thrills and epic quests", "Action", "Adventure");
        addGenreSection(sections, sortedByRating, "Sci-Fi & Fantasy", "Otherworldly journeys and futuristic wonders", "Sci-Fi", "Science Fiction", "Fantasy");
        addGenreSection(sections, sortedByRating, "Animation", "Animated worlds and adventures", "Animation", "Anime");
        addGenreSection(sections, sortedByRating, "Thriller & Mystery", "Edge-of-your-seat suspense and twists", "Thriller", "Mystery", "Suspense");
        addGenreSection(sections, sortedByRating, "Crime & Drama", "Gripping stories, heists, and character drama", "Crime", "Drama", "Gangster", "Mafia");
        addGenreSection(sections, sortedByRating, "Comedy", "Laughter, satire, and feel-good stories", "Comedy");
        addGenreSection(sections, sortedByRating, "Horror", "Chilling tales and scares", "Horror");
        addGenreSection(sections, sortedByRating, "War & History", "Historic battles and true stories", "War", "History", "Biography");
        addGenreSection(sections, sortedByRating, "Romance", "Love stories and heartfelt journeys", "Romance");
        addGenreSection(sections, sortedByRating, "Documentary", "Real-world stories and perspectives", "Documentary");

        // 3. Curated Collections & Franchises (2+ titles so every shelf feels like a real collection)
        Map<String, List<Movie>> franchiseMap = new LinkedHashMap<>();
        for (Movie m : sortedByRating) {
            String col = m.getCollectionName();
            if (col != null && !col.trim().isEmpty()) {
                if (!franchiseMap.containsKey(col)) {
                    franchiseMap.put(col, new ArrayList<>());
                }
                franchiseMap.get(col).add(m);
            }
        }
        for (Map.Entry<String, List<Movie>> entry : franchiseMap.entrySet()) {
            List<Movie> items = dedupeList(entry.getValue());
            if (items.size() >= 2) {
                String fName = entry.getKey();
                addSectionIfNotEmpty(sections, "collection_" + fName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_"),
                        fName, "Collection", "COLLECTION", items);
            }
        }

        // 4. Regional & Language Cinema (shown when non-English cinema is present)
        String[] regionalLanguages = {
                "Kannada", "Hindi", "Tamil", "Telugu", "Malayalam",
                "Korean", "Japanese", "Spanish", "French", "German", "Chinese"
        };
        boolean hasRegional = false;
        for (String lang : regionalLanguages) {
            List<Movie> langMovies = filterByLanguage(sortedByRating, lang);
            if (!langMovies.isEmpty()) {
                hasRegional = true;
                addSectionIfNotEmpty(sections, "lang_" + lang.toLowerCase(Locale.ROOT),
                        lang + " Cinema", "Best of " + lang + " movies", "LANGUAGE", dedupeList(langMovies));
            }
        }
        if (hasRegional) {
            List<Movie> englishMovies = filterByLanguage(sortedByRating, "English");
            if (!englishMovies.isEmpty()) {
                addSectionIfNotEmpty(sections, "lang_english", "English Cinema", "Hollywood & international English titles", "LANGUAGE", dedupeList(englishMovies));
            }
        }

        // 5. All Movies & Shows (A-Z) at the bottom
        List<Movie> alphabetical = new ArrayList<>(allMovies);
        Collections.sort(alphabetical, (a, b) -> {
            String ta = a.getTitle() != null ? a.getTitle() : "";
            String tb = b.getTitle() != null ? b.getTitle() : "";
            return ta.compareToIgnoreCase(tb);
        });
        addSectionIfNotEmpty(sections, "all_movies_az", "All Movies & Shows (A–Z)", "Complete library", "ALL", dedupeList(alphabetical));

        return sections;
    }

    private static void addGenreSection(List<MovieSection> sections, List<Movie> allMovies, String title, String subtitle, String... genreKeywords) {
        List<Movie> matching = new ArrayList<>();
        for (Movie m : allMovies) {
            String g = (m.getGenres() != null ? m.getGenres() : "").toLowerCase(Locale.ROOT);
            for (String kw : genreKeywords) {
                if (g.contains(kw.toLowerCase(Locale.ROOT))) {
                    matching.add(m);
                    break;
                }
            }
        }
        if (!matching.isEmpty()) {
            addSectionIfNotEmpty(sections, "genre_" + title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_"), title, subtitle, "GENRE", dedupeList(matching));
        }
    }

    private static List<Movie> filterByStudio(List<Movie> list, String studio) {
        List<Movie> res = new ArrayList<>();
        String sLower = studio.toLowerCase(Locale.ROOT);
        for (Movie m : list) {
            String st = m.getStudio().toLowerCase(Locale.ROOT);
            if (st.contains(sLower) || (sLower.contains("marvel") && st.contains("marvel"))
                    || (sLower.contains("warner") && st.contains("warner"))
                    || (sLower.contains("universal") && st.contains("universal"))
                    || (sLower.contains("20th century") && (st.contains("fox") || st.contains("20th century")))) {
                res.add(m);
            }
        }
        return res;
    }

    private static List<Movie> filterByLanguage(List<Movie> list, String lang) {
        List<Movie> res = new ArrayList<>();
        String lLower = lang.toLowerCase(Locale.ROOT);
        for (Movie m : list) {
            if (m.getLanguage().equalsIgnoreCase(lLower)) {
                res.add(m);
            }
        }
        return res;
    }

    private static boolean isStandardStudio(String st, String[] targetStudios) {
        String s = st.toLowerCase(Locale.ROOT);
        for (String target : targetStudios) {
            if (s.contains(target.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static List<Movie> dedupeList(List<Movie> list) {
        List<Movie> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Movie m : list) {
            String key = (m.getId() > 0) ? String.valueOf(m.getId()) : m.getTitle().toLowerCase(Locale.ROOT);
            if (seen.add(key)) {
                result.add(m);
            }
        }
        return result;
    }

    private static void addSectionIfNotEmpty(List<MovieSection> sections, String id, String title, String subtitle, String type, List<Movie> movies) {
        if (movies != null && !movies.isEmpty()) {
            sections.add(new MovieSection(id, title, subtitle, type, movies));
        }
    }
}
