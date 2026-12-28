package com.example.samplestickerapp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Searches and downloads emotes from 7TV. Every method blocks, so call them on a background thread. */
final class SevenTvApi {
    private static final String API_URL = "https://api.7tv.app/v4/gql";
    private static final String CDN_URL = "https://cdn.7tv.app/emote/";
    private static final String USER_AGENT = "EmoteStickers-Android";
    private static final int PAGE_SIZE = 60;
    private static final int TIMEOUT_MS = 15_000;
    private static final int MAX_DOWNLOAD_BYTES = 10 * 1024 * 1024;
    private static final String SEARCH_QUERY = "query($query:String,$page:Int,$perPage:Int!){emotes{"
            + "search(query:$query,sort:{sortBy:TOP_ALL_TIME,order:DESCENDING},page:$page,perPage:$perPage)"
            + "{pageCount items{id defaultName flags{nsfw private}}}}}";

    private SevenTvApi() {
    }

    static final class Emote {
        final String id;
        final String name;

        Emote(@NonNull String id, @NonNull String name) {
            this.id = id;
            this.name = name;
        }

        @NonNull
        String previewUrl() {
            return CDN_URL + id + "/2x.webp";
        }
    }

    static final class Page {
        final List<Emote> emotes;
        final boolean hasMore;

        Page(@NonNull List<Emote> emotes, boolean hasMore) {
            this.emotes = emotes;
            this.hasMore = hasMore;
        }
    }

    /**
     * 7TV was reached, but it answered with an error or with something that cannot be used. Any other
     * IOException from this class means the connection failed.
     */
    static final class ServerException extends IOException {
        ServerException(String message) {
            super(message);
        }

        ServerException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Most used emotes first; an empty query lists the most used ones overall. Pages start at 1. */
    @NonNull
    static Page search(@NonNull String query, int page) throws IOException {
        try {
            final JSONObject variables = new JSONObject().put("query", query).put("page", page).put("perPage", PAGE_SIZE);
            final JSONObject request = new JSONObject().put("query", SEARCH_QUERY).put("variables", variables);
            final byte[] response = send(API_URL, request.toString().getBytes(StandardCharsets.UTF_8));
            return parsePage(new String(response, StandardCharsets.UTF_8), page);
        } catch (JSONException e) {
            // Also how a search that 7TV refuses arrives: status 200 with "data": null and "errors".
            throw new ServerException("unexpected answer from 7TV", e);
        }
    }

    private static Page parsePage(String response, int page) throws JSONException {
        final JSONObject search = new JSONObject(response).getJSONObject("data").getJSONObject("emotes").getJSONObject("search");
        final JSONArray items = search.getJSONArray("items");
        final List<Emote> emotes = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            final JSONObject item = items.getJSONObject(i);
            final JSONObject flags = item.getJSONObject("flags");
            final String id = item.getString("id");
            // The id becomes a file name and part of a link, so nothing unusual is let through.
            if (id.matches("[0-9A-Za-z]+") && !flags.optBoolean("nsfw") && !flags.optBoolean("private")) {
                emotes.add(new Emote(id, item.getString("defaultName")));
            }
        }
        return new Page(emotes, page < search.getInt("pageCount"));
    }

    @NonNull
    static byte[] download(@NonNull Emote emote) throws IOException {
        return send(CDN_URL + emote.id + "/4x.webp", null);
    }

    /** POSTs the JSON body, or GETs if there is none. */
    private static byte[] send(String url, @Nullable byte[] body) throws IOException {
        final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(body);
                }
            }
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new ServerException("7TV answered " + connection.getResponseCode());
            }
            try (InputStream in = connection.getInputStream()) {
                final ByteArrayOutputStream out = new ByteArrayOutputStream();
                final byte[] buffer = new byte[16384];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    if (out.size() > MAX_DOWNLOAD_BYTES) {
                        throw new ServerException("the answer from 7TV is too big");
                    }
                }
                return out.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
