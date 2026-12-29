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

        double curLat = 59.8568;
        double curLon = 30.2699;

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

        List<RoutePoint> chain = new ArrayList<>(geoPoints);
        optimizeChainLikeYandex(chain, curLat, curLon);

        List<RoutePoint> result = new ArrayList<>(urgent);
        result.addAll(chain);
        result.addAll(unknownPoints);
        result.addAll(sdekPoints);
        return result;
    }
    private static double[][] fetchRoadDistanceMatrix(double startLat, double startLon, List<RoutePoint> route) {
        try {
            List<String> coords = new ArrayList<>();
            coords.add(String.format(Locale.US, "%.6f,%.6f", startLon, startLat));
            for (RoutePoint p : route) {
                double[] c = getCachedCoords(getEffectiveAddress(p));
                if (c == null) return null;
                coords.add(String.format(Locale.US, "%.6f,%.6f", c[1], c[0]));
            }

            String url = "https://" + "router.project-osrm.org/table/v1/driving/"
                    + String.join(";", coords) + "?annotations=duration";

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "RouteMergerApp/1.4")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();

            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) return null;

            String body = resp.body();
            int durIdx = body.indexOf("\"durations\"");
            if (durIdx < 0) return null;

            String sub = body.substring(durIdx);
            int startArr = sub.indexOf("[[");
            int endArr = sub.indexOf("]]");
            if (startArr < 0 || endArr < 0) return null;

            String matrixStr = sub.substring(startArr + 2, endArr);
            String[] rows = matrixStr.split("\\],\\s*\\[");
            int size = coords.size();
            if (rows.length != size) return null;

            double[][] matrix = new double[size][size];
            for (int r = 0; r < size; r++) {
                String[] vals = rows[r].split(",");
                if (vals.length != size) return null;
                for (int c = 0; c < size; c++) {
                    String v = vals[c].trim();
                    matrix[r][c] = "null".equals(v) ? 999999.0 : Double.parseDouble(v);
                }
            }
            return matrix;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static double getStepCost(int fromNode, int toNode, double[][] roadMatrix,
                                      double startLat, double startLon, List<RoutePoint> route) {
        if (roadMatrix != null) {
            return roadMatrix[fromNode][toNode];
        }
        double[] c1 = (fromNode == 0) ? new double[]{startLat, startLon} : getCachedCoords(getEffectiveAddress(route.get(fromNode - 1)));
        double[] c2 = (toNode == 0) ? new double[]{startLat, startLon} : getCachedCoords(getEffectiveAddress(route.get(toNode - 1)));
        return calcDistanceKm(c1[0], c1[1], c2[0], c2[1]);
    }
    private static void optimizeChainLikeYandex(List<RoutePoint> route, double startLat, double startLon) {
        int n = route.size();
        if (n < 3) return;

        double[][] roadMatrix = fetchRoadDistanceMatrix(startLat, startLon, route);
        List<Integer> order = new ArrayList<>();
        for (int idx = 1; idx <= n; idx++) order.add(idx);

        List<Integer> unvisited = new ArrayList<>(order);
        order.clear();
        int curNode = 0;
        while (!unvisited.isEmpty()) {
            int bestNode = -1;
            double bestVal = Double.MAX_VALUE;
            for (int cand : unvisited) {
                double cost = getStepCost(curNode, cand, roadMatrix, startLat, startLon, route);
                if (cost < bestVal) {
                    bestVal = cost;
                    bestNode = cand;
                }
            }
            order.add(bestNode);
            unvisited.remove(Integer.valueOf(bestNode));
            curNode = bestNode;
        }

        double eps = (roadMatrix != null) ? 5.0 : 0.02;
        boolean improved = true;
        while (improved) {
            improved = false;
            for (int i = 0; i < n - 1; i++) {
                int prevNode = (i == 0) ? 0 : order.get(i - 1);
                int iNode = order.get(i);
                for (int k = i + 1; k < n; k++) {
                    int kNode = order.get(k);
                    int nextNode = (k + 1 < n) ? order.get(k + 1) : -1;

                    double before = getStepCost(prevNode, iNode, roadMatrix, startLat, startLon, route)
                            + (nextNode != -1 ? getStepCost(kNode, nextNode, roadMatrix, startLat, startLon, route) : 0.0);
                    double after = getStepCost(prevNode, kNode, roadMatrix, startLat, startLon, route)
                            + (nextNode != -1 ? getStepCost(iNode, nextNode, roadMatrix, startLat, startLon, route) : 0.0);

                    if (after + eps < before) {
                        Collections.reverse(order.subList(i, k + 1));
                        improved = true;
                        break;
                    }
                }
                if (improved) break;
            }
            if (improved) continue;

            for (int i = 0; i < n; i++) {
                int prevI = (i == 0) ? 0 : order.get(i - 1);
                int currI = order.get(i);
                int nextI = (i + 1 < n) ? order.get(i + 1) : -1;

                double removeGain = getStepCost(prevI, currI, roadMatrix, startLat, startLon, route)
                        + (nextI != -1 ? getStepCost(currI, nextI, roadMatrix, startLat, startLon, route)
                        - getStepCost(prevI, nextI, roadMatrix, startLat, startLon, route) : 0.0);

                int bestPos = -1;
                double bestDelta = eps;

                for (int j = 0; j <= n; j++) {
                    if (j == i || j == i + 1) continue;
                    int prevJ = (j == 0) ? 0 : order.get(j - 1);
                    int nextJ = (j < n) ? order.get(j) : -1;

                    double insertCost = getStepCost(prevJ, currI, roadMatrix, startLat, startLon, route)
                            + (nextJ != -1 ? getStepCost(currI, nextJ, roadMatrix, startLat, startLon, route)
                            - getStepCost(prevJ, nextJ, roadMatrix, startLat, startLon, route) : 0.0);

                    double delta = removeGain - insertCost;
                    if (delta > bestDelta) {
                        bestDelta = delta;
                        bestPos = j;
                    }
                }

                if (bestPos != -1) {
                    int moved = order.remove(i);
                    int targetIdx = (bestPos > i) ? bestPos - 1 : bestPos;
                    order.add(targetIdx, moved);
                    improved = true;
                    break;
                }
            }
        }

        List<RoutePoint> snapshot = new ArrayList<>(route);
        route.clear();
        for (int nodeIdx : order) {
            route.add(snapshot.get(nodeIdx - 1));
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
                        .header("User-Agent", "RouteMergerApp/1.4")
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
            String simplified = clean.replaceAll("(?iu)[,\\s]+(?:к|корп|корпус|стр|строение)\\.?\\s*\\d+[а-яa-z0-9]*", "").trim();
            if (!simplified.equalsIgnoreCase(clean)) {
                coords = queryNominatimStrict(simplified);
            }
        }
        if (coords == null) {
            String streetOnly = clean.replaceAll("[,\\s]+(?:д|дом)?\\.?\\s*\\d+[а-яa-z0-9/\\-]*$", "").trim();
            if (!streetOnly.isEmpty() && !streetOnly.equalsIgnoreCase(clean)) {
                coords = queryNominatimStrict(streetOnly);
            }
        }
        if (coords == null) {
            coords = queryPhotonSpb(clean);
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
                    .header("User-Agent", "RouteMergerApp/1.4")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();

            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            Thread.sleep(650);
            if (resp.statusCode() == 200) {
                String body = resp.body();
                if (body.contains("\"addresstype\":\"city\"") || body.contains("\"addresstype\":\"suburb\"")
                        || body.contains("\"addresstype\":\"island\"") || body.contains("\"class\":\"boundary\"")) {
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

    private static double[] queryPhotonSpb(String cleanAddr) {
        try {
            String q = cleanAddr.toLowerCase().contains("санкт-петербург") ? cleanAddr : "Санкт-Петербург " + cleanAddr;
            String encoded = URLEncoder.encode(q.replace(",", " ").replaceAll("\\s+", " ").trim(), StandardCharsets.UTF_8);
            String host = "https://" + "photon." + "komoot.io";
            String url = host + "/api/?q=" + encoded + "&lat=59.9386&lon=30.3141&limit=1";

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "RouteMergerApp/1.4")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();

            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                String body = resp.body();
                Matcher m = Pattern.compile("\"coordinates\"\\s*:\\s*\\[\\s*([0-9.-]+)\\s*,\\s*([0-9.-]+)\\s*\\]").matcher(body);
                if (m.find()) {
                    double lon = Double.parseDouble(m.group(1));
                    double lat = Double.parseDouble(m.group(2));
                    if (lat >= 58.0 && lat <= 61.5 && lon >= 27.0 && lon <= 35.0) {
                        return new double[]{lat, lon};
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String cleanAddressForMap(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\b\\d{6}\\b", "")
                .replaceAll("(?iu).*муниципальный\\s+округ\\s+(?:№\\s*\\d+|[^,]+),\\s*", "")
                .replaceAll("(?iu)вн\\.тер\\.\\s*г\\.[^,]+,", "")
                .replaceAll("(?iu)\\bул\\.+\\s*(?=[А-ЯЁ])", "улица ")
                .replaceAll("(?iu)\\bпр-кт\\s+|\\bпр\\.+\\s*(?=[А-ЯЁ])", "проспект ")
                .replaceAll("(?iu),\\s*(помещ|пом|ч\\.п|ч\\.к|ком|кв|офис|лит|литера|павильон|участок|магазин)\\.?.*$", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (s.startsWith(",")) s = s.substring(1).trim();

        if (raw.toLowerCase().contains("лахта") && s.toLowerCase().contains("морская")) {
            s = "Ольгино, " + s;
        }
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
