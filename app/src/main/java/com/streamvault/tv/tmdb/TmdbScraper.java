package com.streamvault.tv.tmdb;

import com.streamvault.tv.models.CastMember;
import com.streamvault.tv.models.Movie;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TmdbScraper {

    // TMDb v3 API keys loaded at build time from local.properties (tmdb.api.keys) or TMDB_API_KEYS env var
    private static final List<String> API_KEYS = loadBuildConfigKeys();

    private static List<String> loadBuildConfigKeys() {
        List<String> list = new ArrayList<>();
        String raw = com.streamvault.tv.BuildConfig.TMDB_API_KEYS;
        if (raw != null && !raw.trim().isEmpty()) {
            for (String part : raw.split(",")) {
                String k = part.trim();
                if (!k.isEmpty() && !k.startsWith("YOUR_")) {
                    list.add(k);
                }
            }
        }
        return list;
    }
    private static final String IMAGE_BASE_URL = "https://image.tmdb.org/t/p/";

    public static class CleanedInfo {
        public String title;
        public String year;
        public String resolution;
    }

    public static CleanedInfo parseFileName(String rawName) {
        CleanedInfo info = new CleanedInfo();
        info.resolution = "1080p";

        if (rawName == null || rawName.isEmpty()) {
            info.title = "";
            return info;
        }

        String name = rawName;
        if (name.toLowerCase().endsWith(".fdmdownload") || name.toLowerCase().endsWith(".crdownload") || name.toLowerCase().endsWith(".part")) {
            name = name.substring(0, name.lastIndexOf('.'));
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);

        // Detect resolution
        String lower = name.toLowerCase();
        if (lower.contains("2160p") || lower.contains("4k") || lower.contains("uhd")) {
            info.resolution = "4K HDR";
        } else if (lower.contains("1080p")) {
            info.resolution = "1080p FHD";
        } else if (lower.contains("720p")) {
            info.resolution = "720p HD";
        }

        // Replace dots, underscores, dashes with space
        name = name.replaceAll("[._\\-+]+", " ");

        // Extract 4-digit year (1920 - 2035)
        Pattern yearPattern = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");
        Matcher yearMatcher = yearPattern.matcher(name);
        if (yearMatcher.find()) {
            info.year = yearMatcher.group(1);
            name = name.substring(0, yearMatcher.start()).trim();
        }

        // Strip common scene release tags
        String[] tags = {"1080p", "720p", "2160p", "4k", "bluray", "blu-ray", "blu ray", "web-dl", "web dl", "webrip", "web",
                "dvdrip", "x264", "x265", "hevc", "dts", "ac3", "aac", "repack", "remux", "hdr", "10bit", "hindi", "telugu", "tamil"};
        for (String tag : tags) {
            int idx = name.toLowerCase().indexOf(tag);
            if (idx > 0) {
                name = name.substring(0, idx).trim();
            }
        }

        info.title = name.trim();
        if (info.title.isEmpty()) info.title = rawName;
        return info;
    }

    public static boolean scrapeMetadata(Movie movie, String customApiKey) {
        String baseName = movie.getTitle();
        if (baseName == null || baseName.isEmpty()) {
            baseName = movie.getOriginalFileName();
        }
        CleanedInfo parsed = parseFileName(baseName);
        movie.setResolution(parsed.resolution);

        String titleToSearch = parsed.title;
        if (titleToSearch.isEmpty()) titleToSearch = baseName;

        try {
            JSONObject searchResp = searchTmdb("movie", titleToSearch, parsed.year, customApiKey);
            JSONArray results = searchResp != null ? searchResp.optJSONArray("results") : null;

            // If search with year failed, try without year
            if ((results == null || results.length() == 0) && parsed.year != null) {
                searchResp = searchTmdb("movie", titleToSearch, null, customApiKey);
                results = searchResp != null ? searchResp.optJSONArray("results") : null;
            }

            // Fallback: If folder search failed, try with original file name
            if ((results == null || results.length() == 0) && movie.getOriginalFileName() != null) {
                CleanedInfo fileParsed = parseFileName(movie.getOriginalFileName());
                if (!fileParsed.title.equalsIgnoreCase(titleToSearch)) {
                    searchResp = searchTmdb("movie", fileParsed.title, fileParsed.year, customApiKey);
                    results = searchResp != null ? searchResp.optJSONArray("results") : null;
                }
            }

            if (results == null || results.length() == 0) {
                if (parsed.year != null) movie.setYear(parsed.year);
                return false;
            }

            JSONObject first = results.getJSONObject(0);
            int tmdbId = first.getInt("id");
            movie.setTmdbId(tmdbId);

            // Fetch full movie details with credits and images
            JSONObject details = getTmdbDetails("movie", tmdbId, customApiKey);
            if (details == null) return false;

            String officialTitle = details.optString("title", "");
            if (!officialTitle.isEmpty()) movie.setTitle(officialTitle);

            String tagline = details.optString("tagline", "");
            if (!tagline.isEmpty()) movie.setTagline(tagline);

            String overview = details.optString("overview", "");
            if (!overview.isEmpty()) movie.setOverview(overview);

            double voteAvg = details.optDouble("vote_average", 0.0);
            if (voteAvg > 0.0) {
                movie.setRating(Math.round(voteAvg * 10.0) / 10.0);
            }

            int runtime = details.optInt("runtime", 0);
            if (runtime > 0) movie.setRuntimeMinutes(runtime);

            String releaseDate = details.optString("release_date", "");
            if (releaseDate.length() >= 4) {
                movie.setYear(releaseDate.substring(0, 4));
            } else if (parsed.year != null) {
                movie.setYear(parsed.year);
            }

            // Poster URL (with fallback to images.posters if root poster_path is missing)
            String posterPath = details.isNull("poster_path") ? "" : details.optString("poster_path", "");
            if ("null".equalsIgnoreCase(posterPath)) posterPath = "";
            if (!posterPath.isEmpty()) {
                movie.setPosterUrl(IMAGE_BASE_URL + "w500" + posterPath);
            }

            // 4K Backdrop & Landscape URL (with fallback to images.backdrops if root backdrop_path is missing)
            String backdropPath = details.isNull("backdrop_path") ? "" : details.optString("backdrop_path", "");
            if ("null".equalsIgnoreCase(backdropPath)) backdropPath = "";
            if (!backdropPath.isEmpty()) {
                movie.setBackdropUrl(IMAGE_BASE_URL + "original" + backdropPath);
                movie.setLandscapeUrl(IMAGE_BASE_URL + "w780" + backdropPath);
            }

            // Genres
            JSONArray genresArr = details.optJSONArray("genres");
            if (genresArr != null && genresArr.length() > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < genresArr.length(); i++) {
                    if (i > 0) sb.append(" • ");
                    sb.append(genresArr.getJSONObject(i).optString("name"));
                }
                movie.setGenres(sb.toString());
            }

            // ClearLogo & Poster/Backdrop fallback from images bundle (supports English + regional Indian languages)
            JSONObject imagesObj = details.optJSONObject("images");
            if (imagesObj != null) {
                if (posterPath.isEmpty()) {
                    String bestPoster = pickBestImagePath(imagesObj.optJSONArray("posters"), false);
                    if (!bestPoster.isEmpty()) {
                        movie.setPosterUrl(IMAGE_BASE_URL + "w500" + bestPoster);
                    }
                }
                if (backdropPath.isEmpty()) {
                    String bestBackdrop = pickBestImagePath(imagesObj.optJSONArray("backdrops"), false);
                    if (!bestBackdrop.isEmpty()) {
                        movie.setBackdropUrl(IMAGE_BASE_URL + "original" + bestBackdrop);
                        movie.setLandscapeUrl(IMAGE_BASE_URL + "w780" + bestBackdrop);
                    }
                }
                String bestLogo = pickBestImagePath(imagesObj.optJSONArray("logos"), true);
                if (!bestLogo.isEmpty()) {
                    movie.setLogoUrl(IMAGE_BASE_URL + "w500" + bestLogo);
                }
            }

            // Cast (Top 15 Actors) & Director
            JSONObject credits = details.optJSONObject("credits");
            if (credits != null) {
                JSONArray castArr = credits.optJSONArray("cast");
                if (castArr != null && castArr.length() > 0) {
                    List<CastMember> castList = new ArrayList<>();
                    int limit = Math.min(castArr.length(), 15);
                    for (int i = 0; i < limit; i++) {
                        JSONObject c = castArr.getJSONObject(i);
                        int personId = c.optInt("id", 0);
                        String name = c.optString("name", "");
                        String character = c.optString("character", "");
                        String profilePath = c.isNull("profile_path") ? "" : c.optString("profile_path", "");
                        String profileUrl = (!profilePath.isEmpty() && !"null".equalsIgnoreCase(profilePath))
                                ? (IMAGE_BASE_URL + "w185" + profilePath) : null;
                        castList.add(new CastMember(personId, name, character, profileUrl));
                    }
                    movie.setCast(castList);
                }
                JSONArray crewArr = credits.optJSONArray("crew");
                if (crewArr != null) {
                    StringBuilder dirs = new StringBuilder();
                    for (int i = 0; i < crewArr.length(); i++) {
                        JSONObject cr = crewArr.getJSONObject(i);
                        if ("Director".equalsIgnoreCase(cr.optString("job", ""))) {
                            String dName = cr.optString("name", "").trim();
                            if (!dName.isEmpty()) {
                                if (dirs.length() > 0) dirs.append(", ");
                                dirs.append(dName);
                            }
                        }
                    }
                    if (dirs.length() > 0) {
                        movie.setDirector(dirs.toString());
                    }
                }
            }

            int voteCount = details.optInt("vote_count", 0);
            movie.setVoteCount(voteCount);

            // Production Companies / Studio
            JSONArray prodCompanies = details.optJSONArray("production_companies");
            if (prodCompanies != null && prodCompanies.length() > 0) {
                String chosenStudio = null;
                for (int i = 0; i < prodCompanies.length(); i++) {
                    String sName = prodCompanies.getJSONObject(i).optString("name", "");
                    String lowerS = sName.toLowerCase();
                    if (lowerS.contains("marvel")) { chosenStudio = "Marvel Studios"; break; }
                    if (lowerS.contains("warner bros")) { chosenStudio = "Warner Bros. Pictures"; break; }
                    if (lowerS.contains("universal")) { chosenStudio = "Universal Pictures"; break; }
                    if (lowerS.contains("paramount")) { chosenStudio = "Paramount Pictures"; break; }
                    if (lowerS.contains("columbia") || lowerS.contains("sony")) { chosenStudio = "Sony Pictures"; break; }
                    if (lowerS.contains("20th century") || lowerS.contains("fox")) { chosenStudio = "20th Century Studios"; break; }
                    if (lowerS.contains("pixar")) { chosenStudio = "Pixar"; break; }
                    if (lowerS.contains("dreamworks")) { chosenStudio = "DreamWorks"; break; }
                    if (lowerS.contains("a24")) { chosenStudio = "A24"; break; }
                    if (lowerS.contains("legendary")) { chosenStudio = "Legendary Entertainment"; break; }
                }
                if (chosenStudio == null) {
                    chosenStudio = prodCompanies.getJSONObject(0).optString("name", "");
                }
                if (!chosenStudio.isEmpty()) {
                    movie.setStudio(chosenStudio);
                }
            }

            // Collection / Franchise
            JSONObject collObj = details.optJSONObject("belongs_to_collection");
            if (collObj != null) {
                String cName = collObj.optString("name", "");
                if (!cName.isEmpty()) {
                    movie.setCollectionName(cName);
                }
            }

            // Original Language
            String origLang = details.optString("original_language", "en");
            movie.setLanguage(mapLanguageCode(origLang));

            // OTT Streaming Providers (IN primary + US fallback)
            movie.setOttProviders(extractOttProviders(details));

            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean scrapeTvMetadata(Movie movie, String customApiKey) {
        String seriesName = movie.getTitle();
        if (seriesName == null || seriesName.isEmpty()) seriesName = movie.getOriginalFileName();
        seriesName = seriesName.replaceAll("(?i)[Ss]\\d{1,2}[Ee]\\d{1,2}.*", "").trim();
        seriesName = seriesName.replaceAll("[._\\-+]+", " ").trim();

        try {
            JSONObject searchResp = searchTmdb("tv", seriesName, null, customApiKey);
            JSONArray results = searchResp != null ? searchResp.optJSONArray("results") : null;
            if (results == null || results.length() == 0) {
                return false;
            }

            JSONObject first = results.getJSONObject(0);
            int tmdbId = first.getInt("id");
            movie.setTmdbId(tmdbId);

            JSONObject details = getTmdbDetails("tv", tmdbId, customApiKey);
            if (details == null) return false;

            String name = details.optString("name", "");
            if (!name.isEmpty()) movie.setTitle(name);

            String tagline = details.optString("tagline", "");
            if (!tagline.isEmpty()) movie.setTagline(tagline);

            JSONArray createdBy = details.optJSONArray("created_by");
            if (createdBy != null && createdBy.length() > 0) {
                StringBuilder creators = new StringBuilder();
                for (int i = 0; i < createdBy.length(); i++) {
                    String cName = createdBy.getJSONObject(i).optString("name", "").trim();
                    if (!cName.isEmpty()) {
                        if (creators.length() > 0) creators.append(", ");
                        creators.append(cName);
                    }
                }
                if (creators.length() > 0) movie.setDirector(creators.toString());
            }

            String overview = details.optString("overview", "");
            if (!overview.isEmpty()) movie.setOverview(overview);

            double voteAvg = details.optDouble("vote_average", 0.0);
            if (voteAvg > 0.0) {
                movie.setRating(Math.round(voteAvg * 10.0) / 10.0);
            }

            String firstAir = details.optString("first_air_date", "");
            if (firstAir.length() >= 4) movie.setYear(firstAir.substring(0, 4));

            JSONArray runtimes = details.optJSONArray("episode_run_time");
            if (runtimes != null && runtimes.length() > 0) {
                movie.setRuntimeMinutes(runtimes.getInt(0));
            }

            String posterPath = details.isNull("poster_path") ? "" : details.optString("poster_path", "");
            if ("null".equalsIgnoreCase(posterPath)) posterPath = "";
            if (!posterPath.isEmpty()) movie.setPosterUrl(IMAGE_BASE_URL + "w500" + posterPath);

            String backdropPath = details.isNull("backdrop_path") ? "" : details.optString("backdrop_path", "");
            if ("null".equalsIgnoreCase(backdropPath)) backdropPath = "";
            if (!backdropPath.isEmpty()) {
                movie.setBackdropUrl(IMAGE_BASE_URL + "original" + backdropPath);
                movie.setLandscapeUrl(IMAGE_BASE_URL + "w780" + backdropPath);
            }

            JSONArray genresArr = details.optJSONArray("genres");
            if (genresArr != null && genresArr.length() > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < genresArr.length(); i++) {
                    if (i > 0) sb.append(" • ");
                    sb.append(genresArr.getJSONObject(i).optString("name"));
                }
                movie.setGenres(sb.toString());
            }

            JSONObject imagesObj = details.optJSONObject("images");
            if (imagesObj != null) {
                if (posterPath.isEmpty()) {
                    String bestPoster = pickBestImagePath(imagesObj.optJSONArray("posters"), false);
                    if (!bestPoster.isEmpty()) movie.setPosterUrl(IMAGE_BASE_URL + "w500" + bestPoster);
                }
                if (backdropPath.isEmpty()) {
                    String bestBackdrop = pickBestImagePath(imagesObj.optJSONArray("backdrops"), false);
                    if (!bestBackdrop.isEmpty()) {
                        movie.setBackdropUrl(IMAGE_BASE_URL + "original" + bestBackdrop);
                        movie.setLandscapeUrl(IMAGE_BASE_URL + "w780" + bestBackdrop);
                    }
                }
                String bestLogo = pickBestImagePath(imagesObj.optJSONArray("logos"), true);
                if (!bestLogo.isEmpty()) {
                    movie.setLogoUrl(IMAGE_BASE_URL + "w500" + bestLogo);
                }
            }

            JSONObject credits = details.optJSONObject("credits");
            if (credits != null) {
                JSONArray castArr = credits.optJSONArray("cast");
                if (castArr != null && castArr.length() > 0) {
                    List<CastMember> castList = new ArrayList<>();
                    int limit = Math.min(castArr.length(), 15);
                    for (int i = 0; i < limit; i++) {
                        JSONObject c = castArr.getJSONObject(i);
                        int personId = c.optInt("id", 0);
                        String profilePath = c.isNull("profile_path") ? "" : c.optString("profile_path", "");
                        String profileUrl = (!profilePath.isEmpty() && !"null".equalsIgnoreCase(profilePath))
                                ? (IMAGE_BASE_URL + "w185" + profilePath) : null;
                        castList.add(new CastMember(personId, c.optString("name"), c.optString("character"), profileUrl));
                    }
                    movie.setCast(castList);
                }
            }

            String origLang = details.optString("original_language", "");
            if (!origLang.isEmpty()) {
                movie.setLanguage(mapLanguageCode(origLang));
            }
            movie.setOttProviders(extractOttProviders(details));
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private static JSONObject searchTmdb(String type, String query, String year, String customApiKey) {
        try {
            String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8.name());
            List<String> keys = getAvailableKeys(customApiKey);

            for (String key : keys) {
                String path = "/3/search/" + type + "?api_key=" + key + "&query=" + encodedQuery + "&include_adult=false";
                if (year != null && !year.isEmpty() && "movie".equals(type)) {
                    path += "&year=" + year;
                }
                String json = httpGetTmdbPath(path);
                if (json == null) {
                    // Network error — don't waste time trying 3 more keys on the same dead connection
                    break;
                }
                if (!json.isEmpty() && !json.contains("\"status_code\":7")) {
                    return new JSONObject(json);
                }
            }
        } catch (Exception e) {
            android.util.Log.w("TmdbScraper", "searchTmdb error: " + e.getMessage());
        }
        return null;
    }

    private static String pickBestImagePath(JSONArray arr, boolean preferPng) {
        if (arr == null || arr.length() == 0) return "";
        String enMatch = "";
        String nullMatch = "";
        String regionalMatch = "";
        String fallbackMatch = "";
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null || item.isNull("file_path")) continue;
            String fPath = item.optString("file_path", "").trim();
            if (fPath.isEmpty() || "null".equalsIgnoreCase(fPath)) continue;
            boolean isPng = fPath.toLowerCase().endsWith(".png");
            String lang = item.isNull("iso_639_1") ? "" : item.optString("iso_639_1", "").trim().toLowerCase();
            if ("null".equals(lang)) lang = "";

            if (fallbackMatch.isEmpty()) fallbackMatch = fPath;
            if (preferPng && !isPng) continue;

            if ("en".equals(lang)) {
                if (enMatch.isEmpty()) enMatch = fPath;
            } else if (lang.isEmpty()) {
                if (nullMatch.isEmpty()) nullMatch = fPath;
            } else {
                if (regionalMatch.isEmpty()) regionalMatch = fPath;
            }
        }
        if (!enMatch.isEmpty()) return enMatch;
        if (!nullMatch.isEmpty()) return nullMatch;
        if (!regionalMatch.isEmpty()) return regionalMatch;
        return fallbackMatch;
    }

    private static JSONObject getTmdbDetails(String type, int tmdbId, String customApiKey) {
        try {
            List<String> keys = getAvailableKeys(customApiKey);
            for (String key : keys) {
                String path = "/3/" + type + "/" + tmdbId +
                        "?api_key=" + key + "&append_to_response=credits,images,watch/providers&include_image_language=en,hi,te,ta,kn,ml,null";
                String json = httpGetTmdbPath(path);
                if (json == null) break;
                if (!json.isEmpty() && !json.contains("\"status_code\":7")) {
                    return new JSONObject(json);
                }
            }
        } catch (Exception e) {
            android.util.Log.w("TmdbScraper", "getTmdbDetails error: " + e.getMessage());
        }
        return null;
    }

    /**
     * Lightweight TMDB search to verify the true original_language of a movie or TV show.
     * Returns null on network failure so callers don't overwrite valid data when offline.
     */
    public static String fetchOriginalLanguageForMovie(Movie movie) {
        if (movie == null) return null;
        try {
            String type = (movie.isTvShow() || "TV Shows".equalsIgnoreCase(movie.getCategory())) ? "tv" : "movie";
            String title = movie.getTitle();
            if (title == null || title.trim().isEmpty()) {
                title = parseFileName(movie.getOriginalFileName()).title;
            }
            String year = movie.getYear();
            JSONObject searchResp = searchTmdb(type, title, "movie".equals(type) ? year : null, null);
            JSONArray results = searchResp != null ? searchResp.optJSONArray("results") : null;
            if ((results == null || results.length() == 0) && year != null) {
                searchResp = searchTmdb(type, title, null, null);
                results = searchResp != null ? searchResp.optJSONArray("results") : null;
            }
            if (results == null || results.length() == 0) return null;
            String origLang = results.getJSONObject(0).optString("original_language", "");
            if (origLang.isEmpty()) return null;
            return mapLanguageCode(origLang);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Lightweight TMDB lookup to backfill OTT streaming providers for already-cached movies/shows.
     * Returns null on network failure so the caller can retry later instead of caching empty results.
     */
    public static String fetchOttProvidersForMovie(Movie movie) {
        if (movie == null) return "";
        try {
            String type = (movie.isTvShow() || "TV Shows".equalsIgnoreCase(movie.getCategory())) ? "tv" : "movie";
            String title = movie.getTitle();
            if (title == null || title.trim().isEmpty()) {
                title = parseFileName(movie.getOriginalFileName()).title;
            }
            String year = movie.getYear();
            JSONObject searchResp = searchTmdb(type, title, "movie".equals(type) ? year : null, null);
            if (searchResp == null) return null; // network failure
            JSONArray results = searchResp.optJSONArray("results");
            if ((results == null || results.length() == 0) && year != null) {
                searchResp = searchTmdb(type, title, null, null);
                if (searchResp == null) return null;
                results = searchResp.optJSONArray("results");
            }
            if (results == null || results.length() == 0) return "";
            int tmdbId = results.getJSONObject(0).getInt("id");

            List<String> keys = getAvailableKeys(null);
            for (String key : keys) {
                String path = "/3/" + type + "/" + tmdbId + "/watch/providers?api_key=" + key;
                String json = httpGetTmdbPath(path);
                if (json == null) return null;
                if (!json.isEmpty() && !json.contains("\"status_code\":7")) {
                    JSONObject wrapper = new JSONObject();
                    wrapper.put("watch/providers", new JSONObject(json));
                    String found = extractOttProviders(wrapper);
                    android.util.Log.d("TmdbScraper", "OTT for " + title + " -> [" + found + "]");
                    return found;
                }
            }
        } catch (Exception e) {
            android.util.Log.w("TmdbScraper", "fetchOttProviders error for " + movie.getTitle() + ": " + e.getMessage());
            return null;
        }
        return "";
    }

    private static String httpGetTmdbPath(String path) {
        // Try official alternate api.tmdb.org first (avoids ISP SNI throttling in India), fallback to api.themoviedb.org
        String res = httpGet("https://api.tmdb.org" + path);
        if (res != null) return res;
        return httpGet("https://api.themoviedb.org" + path);
    }

    public static String extractOttProviders(JSONObject details) {
        if (details == null) return "";
        JSONObject wp = details.optJSONObject("watch/providers");
        if (wp == null) return "";
        JSONObject results = wp.optJSONObject("results");
        if (results == null) return "";

        java.util.LinkedHashSet<String> matched = new java.util.LinkedHashSet<>();

        // Primary region: India (IN) — flatrate, free, ads first
        JSONObject inObj = results.optJSONObject("IN");
        if (inObj != null) {
            collectProvidersFromArray(inObj.optJSONArray("flatrate"), matched, false);
            collectProvidersFromArray(inObj.optJSONArray("free"), matched, false);
            collectProvidersFromArray(inObj.optJSONArray("ads"), matched, false);
            // Include Apple TV Store & Amazon Video store entries in IN so Apple TV+ / Prime hubs stay rich
            collectProvidersFromArray(inObj.optJSONArray("rent"), matched, true);
            collectProvidersFromArray(inObj.optJSONArray("buy"), matched, true);
        }

        // Secondary fallback: US flatrate (captures global originals & Disney+/HBO/Prime when IN metadata lags)
        JSONObject usObj = results.optJSONObject("US");
        if (usObj != null) {
            collectProvidersFromArray(usObj.optJSONArray("flatrate"), matched, false);
        }

        // Build comma-separated canonical keys
        StringBuilder sb = new StringBuilder();
        for (String key : matched) {
            if (sb.length() > 0) sb.append(",");
            sb.append(key);
        }
        return sb.toString();
    }

    private static void collectProvidersFromArray(JSONArray arr, java.util.Set<String> out, boolean storeOnly) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            int id = p.optInt("provider_id", -1);
            String name = p.optString("provider_name", "").toLowerCase();

            if (storeOnly) {
                // Only capture Apple TV (2) and Amazon Video (10) from rent/buy store listings
                if (id == 2 || name.contains("apple tv")) {
                    out.add("appletv");
                } else if (id == 10 || name.contains("amazon video")) {
                    out.add("prime");
                }
                continue;
            }

            if (id == 8 || id == 1796 || name.contains("netflix")) {
                out.add("netflix");
            } else if (id == 119 || id == 9 || id == 2100 || name.contains("prime video") || name.contains("amazon prime")) {
                out.add("prime");
            } else if (id == 2336 || id == 122 || id == 220 || id == 337 || id == 1899 || id == 384
                    || name.contains("hotstar") || name.contains("jio") || name.contains("disney")) {
                out.add("jiohotstar");
            } else if (id == 350 || id == 2243 || name.contains("apple tv")) {
                out.add("appletv");
            } else if (id == 237 || id == 2180 || name.contains("sony liv") || name.contains("sonyliv") || name.contains("sony pictures")) {
                out.add("sonyliv");
            }
        }
    }

    private static List<String> getAvailableKeys(String customApiKey) {
        List<String> keys = new ArrayList<>();
        if (customApiKey != null && !customApiKey.isEmpty()) keys.add(customApiKey);
        keys.addAll(API_KEYS);
        return keys;
    }

    private static String httpGet(String urlStr) {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(9000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android TV; DIVA/2.0)");
                conn.setRequestProperty("Accept", "application/json");

                int code = conn.getResponseCode();
                if (code == 200) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        response.append(line);
                    }
                    reader.close();
                    return response.toString();
                } else {
                    android.util.Log.w("TmdbScraper", "HTTP " + code + " for " + url.getHost() + url.getPath());
                    if (code == 401 || code == 403) {
                        return "{\"status_code\":7}";
                    }
                    if (code >= 400 && code < 500 && code != 429) {
                        return null;
                    }
                }
            } catch (Exception e) {
                android.util.Log.w("TmdbScraper", "httpGet attempt " + (attempt + 1) + " failed (" + urlStr.substring(0, Math.min(48, urlStr.length())) + "): " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (attempt == 0) {
                try { Thread.sleep(350); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return null;
    }

    public static String mapLanguageCode(String code) {
        if (code == null || code.trim().isEmpty()) return "English";
        String clean = code.trim().toLowerCase();
        int dash = clean.indexOf('-');
        if (dash > 0) clean = clean.substring(0, dash);
        switch (clean) {
            case "kn": case "kan": case "kannada": return "Kannada";
            case "hi": case "hin": case "hindi": return "Hindi";
            case "ta": case "tam": case "tamil": return "Tamil";
            case "te": case "tel": case "telugu": return "Telugu";
            case "ml": case "mal": case "malayalam": return "Malayalam";
            case "en": case "eng": case "english": return "English";
            case "ja": case "jpn": case "japanese": return "Japanese";
            case "ko": case "kor": case "korean": return "Korean";
            case "zh": case "zho": case "chi": case "chinese": return "Chinese";
            case "es": case "spa": case "spanish": return "Spanish";
            case "fr": case "fra": case "fre": case "french": return "French";
            case "de": case "deu": case "ger": case "german": return "German";
            case "it": case "ita": case "italian": return "Italian";
            case "pt": case "por": case "portuguese": return "Portuguese";
            case "ru": case "rus": case "russian": return "Russian";
            case "ar": case "ara": case "arabic": return "Arabic";
            default:
                try {
                    String display = new java.util.Locale(clean).getDisplayLanguage(java.util.Locale.ENGLISH);
                    if (display != null && !display.isEmpty() && !display.equalsIgnoreCase(clean)) {
                        return display;
                    }
                } catch (Exception ignored) {}
                return "English";
        }
    }
}
