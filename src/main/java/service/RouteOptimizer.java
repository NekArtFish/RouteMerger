package service;

import model.DeliveryItem;
import model.RoutePoint;
import model.RouteSheet;

import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RouteOptimizer {

    private static final File CACHE_FILE = new File("geo_cache.txt");
    private static final Map<String, double[]> GEO_CACHE = new HashMap<>();
    private static boolean cacheLoaded = false;

    private static final Pattern DEADLINE_PATTERN =
            Pattern.compile("до\\s*(\\d{1,2})[:.]\\d{2}", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern ACTUAL_DELIVERY_PATTERN =
            Pattern.compile("доставка\\s+(?:товара\\s+)?на\\s*(?:адрес\\s*:\\s*)?([^\\n\\r,]+,\\s*д\\.?\\s*\\d+[^\\n\\r]*)",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public static List<String> findDeadlineNotes(List<RouteSheet> sheets) {
        List<String> found = new ArrayList<>();
        if (sheets == null) return found;

        for (RouteSheet sheet : sheets) {
            for (RoutePoint point : sheet.getPoints()) {
                int hour = extractDeadlineHour(point);
                if (hour < 99) {
                    String shortAddr = cleanAddressForMap(getEffectiveAddress(point));
                    String entry = "• " + shortAddr + " (приёмка до " + hour + ":00)";
                    if (!found.contains(entry)) {
                        found.add(entry);
                    }
                }
            }
        }
        return found;
    }
    public static boolean isWarehouseConfirmed(String input) {
        if (input == null || input.trim().isEmpty()) return false;
        String trimmed = input.trim();
        if (trimmed.matches("^([0-9.-]+)\\s*[,;\\s]\\s*([0-9.-]+)$")) {
            return true;
        }
        loadCache();
        return getCachedCoords(trimmed) != null;
    }

    public static String buildYandexMultiRouteUrl(List<RoutePoint> orderedPoints, String warehouseInput) {
        loadCache();
        List<String> routeWaypoints = new ArrayList<>();

        String cleanWh = cleanAddressForMap(warehouseInput);
        double[] whCoords = resolveWarehouseCoords(warehouseInput);
        if (whCoords != null) {
            routeWaypoints.add(String.format(Locale.US, "%.6f,%.6f", whCoords[0], whCoords[1]));
        } else if (!cleanWh.isEmpty()) {
            String whQuery = cleanWh.toLowerCase().contains("санкт-петербург") ? cleanWh : "Санкт-Петербург, " + cleanWh;
            routeWaypoints.add(URLEncoder.encode(whQuery, StandardCharsets.UTF_8));
        }

        for (RoutePoint p : orderedPoints) {
            if (isSdekOrOtherCity(p)) continue;
            String effAddr = getEffectiveAddress(p);
            double[] c = getCachedCoords(effAddr);
            if (c == null) {
                resolveCoordinates(effAddr);
                c = getCachedCoords(effAddr);
            }
            if (c != null) {
                String pair = String.format(Locale.US, "%.6f,%.6f", c[0], c[1]);
                if (routeWaypoints.isEmpty() || !routeWaypoints.get(routeWaypoints.size() - 1).equals(pair)) {
                    routeWaypoints.add(pair);
                }
            } else {
                String cleanAddr = cleanAddressForMap(effAddr);
                // Отсекаем пустые или слишком короткие обрывки (меньше 5 символов), чтобы не ставить "Санкт-Петербург" в центр
                if (cleanAddr.length() >= 5 && !cleanAddr.equalsIgnoreCase("санкт-петербург")) {
                    String low = cleanAddr.toLowerCase();
                    String fullAddr = (low.contains("санкт-петербург") || low.contains("ленинград") || low.contains("обл"))
                            ? cleanAddr
                            : (isLeningradOblastCity(low) ? "Ленинградская область, " + cleanAddr : "Санкт-Петербург, " + cleanAddr);
                    String encodedAddr = URLEncoder.encode(fullAddr, StandardCharsets.UTF_8);
                    if (routeWaypoints.isEmpty() || !routeWaypoints.get(routeWaypoints.size() - 1).equals(encodedAddr)) {
                        routeWaypoints.add(encodedAddr);
                    }
                }
            }

        }
        saveCache();

        if (routeWaypoints.size() < 2) return null;
        return "https://" + "yandex.ru/maps/2/saint-petersburg/?mode=routes&rtext="
                + String.join("~", routeWaypoints) + "&rtt=auto";
    }


    public static List<RoutePoint> optimize(List<RoutePoint> points, boolean optimizeByArea,
                                            boolean prioritizeDeadlines, String warehouseInput) {
        List<RoutePoint> remaining = new ArrayList<>(points);
        if (!optimizeByArea && !prioritizeDeadlines) {
            return remaining;
        }

        double curLat = 59.8650;
        double curLon = 30.2580;

        if (optimizeByArea) {
            loadCache();
            double[] whCoords = resolveWarehouseCoords(warehouseInput);
            if (whCoords != null) {
                curLat = whCoords[0];
                curLon = whCoords[1];
            }
            for (RoutePoint p : remaining) {
                if (!isSdekOrOtherCity(p)) {
                    resolveCoordinates(getEffectiveAddress(p));
                }
            }
            saveCache();
        }

        List<RoutePoint> urgent = new ArrayList<>();
        if (prioritizeDeadlines) {
            Iterator<RoutePoint> it = remaining.iterator();
            while (it.hasNext()) {
                RoutePoint p = it.next();
                if (extractDeadlineHour(p) < 99) {
                    urgent.add(p);
                    it.remove();
                }
            }
            urgent.sort(Comparator.comparingInt(RouteOptimizer::extractDeadlineHour));
            for (RoutePoint u : urgent) {
                double[] coords = getCachedCoords(getEffectiveAddress(u));
                if (coords != null) {
                    curLat = coords[0];
                    curLon = coords[1];
                }
            }
        }

        if (!optimizeByArea) {
            List<RoutePoint> res = new ArrayList<>(urgent);
            res.addAll(remaining);
            return res;
        }

        List<RoutePoint> sdekPoints = new ArrayList<>();
        List<RoutePoint> geoPoints = new ArrayList<>();
        List<RoutePoint> unknownPoints = new ArrayList<>();

        for (RoutePoint p : remaining) {
            if (isSdekOrOtherCity(p)) {
                sdekPoints.add(p);
            } else if (getCachedCoords(getEffectiveAddress(p)) != null) {
                geoPoints.add(p);
            } else {
                unknownPoints.add(p);
            }
        }

        // 1. Первичная сборка ближайшего соседа от последней точки
        List<RoutePoint> chain = new ArrayList<>();
        double walkLat = curLat;
        double walkLon = curLon;
        List<RoutePoint> pool = new ArrayList<>(geoPoints);
        while (!pool.isEmpty()) {
            RoutePoint best = null;
            double bestDist = Double.MAX_VALUE;
            for (RoutePoint cand : pool) {
                double[] c = getCachedCoords(getEffectiveAddress(cand));
                double d = calcDistanceKm(walkLat, walkLon, c[0], c[1]);
                if (d < bestDist) {
                    bestDist = d;
                    best = cand;
                }
            }
            chain.add(best);
            pool.remove(best);
            double[] c = getCachedCoords(getEffectiveAddress(best));
            walkLat = c[0];
            walkLon = c[1];
        }

        // 2. Развязывание петель и возвратов (2-opt для открытого маршрута)
        applyTwoOpt(chain, curLat, curLon);

        List<RoutePoint> result = new ArrayList<>(urgent);
        result.addAll(chain);
        result.addAll(unknownPoints);
        result.addAll(sdekPoints);
        return result;
    }

    private static void applyTwoOpt(List<RoutePoint> route, double startLat, double startLon) {
        int n = route.size();
        if (n < 3) return;
        boolean improved = true;
        while (improved) {
            improved = false;
            for (int i = 0; i < n - 1; i++) {
                double[] prevC = (i == 0) ? new double[]{startLat, startLon} : getCachedCoords(getEffectiveAddress(route.get(i - 1)));
                double[] iC = getCachedCoords(getEffectiveAddress(route.get(i)));
                for (int k = i + 1; k < n; k++) {
                    double[] kC = getCachedCoords(getEffectiveAddress(route.get(k)));
                    double[] nextC = (k + 1 < n) ? getCachedCoords(getEffectiveAddress(route.get(k + 1))) : null;

                    double before = calcDistanceKm(prevC[0], prevC[1], iC[0], iC[1])
                            + (nextC != null ? calcDistanceKm(kC[0], kC[1], nextC[0], nextC[1]) : 0.0);
                    double after = calcDistanceKm(prevC[0], prevC[1], kC[0], kC[1])
                            + (nextC != null ? calcDistanceKm(iC[0], iC[1], nextC[0], nextC[1]) : 0.0);

                    if (after + 0.05 < before) {
                        Collections.reverse(route.subList(i, k + 1));
                        improved = true;
                        break;
                    }
                }
                if (improved) break;
            }
        }
    }

    private static String getEffectiveAddress(RoutePoint point) {
        for (DeliveryItem item : point.getItems()) {
            String info = item.getAdditionalInfo();
            if (info == null || info.isEmpty()) continue;
            Matcher m = ACTUAL_DELIVERY_PATTERN.matcher(info);
            if (m.find()) {
                return m.group(1).trim();
            }
        }
        return point.getAddress();
    }

    private static boolean isSdekOrOtherCity(RoutePoint point) {
        for (DeliveryItem item : point.getItems()) {
            String info = item.getAdditionalInfo();
            if (info != null) {
                String lowInfo = info.toLowerCase();
                if (lowInfo.contains("сдэк") || lowInfo.contains("пэк") || lowInfo.contains("деловые линии")
                        || lowInfo.contains("байкал") || lowInfo.contains("энергия") || lowInfo.contains("тк ")) {
                    return true;
                }
            }
        }
        String addr = point.getAddress() != null ? point.getAddress().toLowerCase() : "";
        String[] remoteCities = {
                "мурманск", "москва", "архангельск", "петрозаводск", "великий новгород",
                "псков", "вологда", "череповец", "калининград", "сыктывкар", "тверь", "ярославль"
        };
        for (String city : remoteCities) {
            if (addr.contains(city)) return true;
        }
        return false;
    }

    private static boolean isLeningradOblastCity(String lowerAddr) {
        String[] loCities = {
                "всеволожск", "гатчина", "выборг", "тосно", "кировск", "луга", "сосновый бор",
                "тихвин", "кириши", "кингисепп", "волхов", "сланцы", "приозерск", "подпорожье",
                "лодейное поле", "бокситогорск", "пикалево", "пикалёво", "сертолово", "мурино",
                "кудрово", "бугры", "новое девяткино", "янино", "колтуши", "разметелево",
                "никольское", "отрадное", "шлиссельбург", "коммунар", "сиверский", "волосово",
                "рощино", "рощинское", "токсово", "сосново", "приморск", "светогорск", "ивангород"
        };
        for (String city : loCities) {
            if (lowerAddr.contains(city)) return true;
        }
        return false;
    }

    private static double[] resolveWarehouseCoords(String input) {
        if (input == null || input.trim().isEmpty()) return null;
        String trimmed = input.trim();

        Matcher coordMatcher = Pattern.compile("^([0-9.-]+)\\s*[,;\\s]\\s*([0-9.-]+)$").matcher(trimmed);
        if (coordMatcher.find()) {
            try {
                return new double[]{
                        Double.parseDouble(coordMatcher.group(1)),
                        Double.parseDouble(coordMatcher.group(2))
                };
            } catch (NumberFormatException ignored) {
            }
        }

        resolveCoordinates(trimmed);
        return getCachedCoords(trimmed);
    }
    public static String resolvePrettyAddress(String input) {
        if (input == null || input.trim().isEmpty()) return null;
        String trimmed = input.trim();
        loadCache();

        Matcher coordMatcher = Pattern.compile("^([0-9.-]+)\\s*[,;\\s]\\s*([0-9.-]+)$").matcher(trimmed);
        if (coordMatcher.find()) {
            try {
                double lat = Double.parseDouble(coordMatcher.group(1));
                double lon = Double.parseDouble(coordMatcher.group(2));
                String host = "https://" + "nominatim." + "openstreetmap.org";
                String url = host + "/reverse?lat=" + lat + "&lon=" + lon + "&format=json&accept-language=ru";

                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("User-Agent", "RouteMergerApp/1.4 (contact@routemerger.local)")
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();

                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    String body = resp.body();
                    String road = extractJsonField(body, "road");
                    String house = extractJsonField(body, "house_number");
                    String city = extractJsonField(body, "city");
                    if (city.isEmpty()) city = extractJsonField(body, "town");

                    String pretty = (city.isEmpty() ? "Санкт-Петербург" : city)
                            + (road.isEmpty() ? "" : ", " + road)
                            + (house.isEmpty() ? "" : ", " + house);

                    GEO_CACHE.put(cleanAddressForMap(pretty).toLowerCase(), new double[]{lat, lon});
                    saveCache();
                    return pretty;
                }
            } catch (Exception ignored) {
            }
            return null;
        }

        resolveCoordinates(trimmed);
        saveCache();
        double[] coords = getCachedCoords(trimmed);
        if (coords != null) {
            String clean = cleanAddressForMap(trimmed);
            String low = clean.toLowerCase();
            if (low.contains("санкт-петербург") || low.contains("ленинград") || low.contains("обл")) {
                return clean;
            }
            return isLeningradOblastCity(low) ? "Ленинградская область, " + clean : "Санкт-Петербург, " + clean;
        }
        return null;
    }

    private static String extractJsonField(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":\"([^\"]+)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }
    private static int extractDeadlineHour(RoutePoint point) {
        int earliest = 99;
        for (DeliveryItem item : point.getItems()) {
            String info = item.getAdditionalInfo();
            if (info == null || info.isEmpty()) continue;
            Matcher m = DEADLINE_PATTERN.matcher(info);
            while (m.find()) {
                try {
                    int hour = Integer.parseInt(m.group(1));
                    if (hour >= 7 && hour <= 22 && hour < earliest) {
                        earliest = hour;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return earliest;
    }

    private static double[] getCachedCoords(String rawAddress) {
        String key = cleanAddressForMap(rawAddress).toLowerCase();
        return GEO_CACHE.get(key);
    }

    private static void resolveCoordinates(String rawAddress) {
        String clean = cleanAddressForMap(rawAddress);
        String key = clean.toLowerCase();
        if (key.isEmpty() || GEO_CACHE.containsKey(key)) return;

        double[] coords = queryNominatimStrict(clean);
        if (coords == null) {
            // Пробуем упрощённый запрос: убираем корпус/строение (например "58 к. 1" -> "58")
            String simplified = clean.replaceAll("(?iu)[,\\s]+(?:к|корп|корпус|стр|строение)\\.?\\s*\\d+[а-яa-z0-9]*", "").trim();
            if (!simplified.equalsIgnoreCase(clean)) {
                coords = queryNominatimStrict(simplified);
            }
        }
        if (coords != null) {
            GEO_CACHE.put(key, coords);
        }
    }

    private static double[] queryNominatimStrict(String cleanAddr) {
        try {
            String low = cleanAddr.toLowerCase();
            String query;
            if (low.contains("санкт-петербург") || low.contains("ленинград") || low.contains("обл")) {
                query = cleanAddr;
            } else if (isLeningradOblastCity(low)) {
                query = "Ленинградская область, " + cleanAddr;
            } else {
                query = "Санкт-Петербург, " + cleanAddr;
            }
            query = query.replace(",", " ").replaceAll("\\s+", " ").trim();

            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            String host = "https://" + "nominatim." + "openstreetmap.org";
            String url = host + "/search?q=" + encoded + "&format=json&limit=1";

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "RouteMergerApp/1.4 (contact@routemerger.local)")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();

            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            Thread.sleep(650);
            if (resp.statusCode() == 200) {
                String body = resp.body();
                // Отсекаем общие центры города/острова, если не найден конкретный дом/улица
                if (body.contains("\"addresstype\":\"city\"") || body.contains("\"addresstype\":\"suburb\"")
                        || body.contains("\"class\":\"boundary\"")) {
                    return null;
                }
                Matcher latM = Pattern.compile("\"lat\":\"([0-9.-]+)\"").matcher(body);
                Matcher lonM = Pattern.compile("\"lon\":\"([0-9.-]+)\"").matcher(body);
                if (latM.find() && lonM.find()) {
                    return new double[]{Double.parseDouble(latM.group(1)), Double.parseDouble(lonM.group(1))};
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }



    private static String cleanAddressForMap(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\b\\d{6}\\b", "")
                .replaceAll("(?iu)вн\\.тер\\.г\\.[^,]+,", "")
                .replaceAll("(?iu)муниципальный\\s+округ[^,]+,", "")
                .replaceAll("(?iu)\\bул\\s+(?=[А-ЯЁ])", "улица ")
                .replaceAll("(?iu)\\bпр\\s+(?=[А-ЯЁ])", "проспект ")
                .replaceAll("(?iu),\\s*(помещ|пом|ч\\.п|ч\\.к|ком|кв|офис|лит|литера|павильон|участок|магазин)\\.?.*$", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (s.startsWith(",")) s = s.substring(1).trim();
        return s;
    }


    private static double calcDistanceKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static void loadCache() {
        if (cacheLoaded) return;
        cacheLoaded = true;
        if (!CACHE_FILE.exists()) return;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(CACHE_FILE), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] parts = line.split("\\|");
                if (parts.length == 3) {
                    GEO_CACHE.put(parts[0], new double[]{Double.parseDouble(parts[1]), Double.parseDouble(parts[2])});
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void saveCache() {
        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(CACHE_FILE), StandardCharsets.UTF_8))) {
            for (Map.Entry<String, double[]> e : GEO_CACHE.entrySet()) {
                pw.println(e.getKey() + "|" + e.getValue()[0] + "|" + e.getValue()[1]);
            }
        } catch (Exception ignored) {
        }
    }
}
