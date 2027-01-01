/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import org.json.JSONObject;

public class HourlyTest {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Hourly case " + checks);
        checks++;
    }

    private static Forecast parse(String args) {
        String response = "{\"action\":\"weather\",\"city\":\"\",\"day\":1,\"weekly\":false," + args + "}";
        Reply reply = AssistantRouter.INSTANCE.decode(response, new Forecast("杭州", 0, false), "");
        return ((Reply.WeatherRequest) reply).getForecast();
    }

    public static void main(String[] args) throws Exception {
        TestStrings.use(java.util.Locale.CHINA);
        JSONObject data = new JSONObject("""
                {"daily":{"time":["2026-12-31","2027-01-01"]},
                 "hourly":{"time":["2026-12-31T08:00","2027-01-01T08:00","2027-01-01T09:00"],
                  "temperature_2m":[18,4,5],"apparent_temperature":[18,2,null],
                  "wind_speed_10m":[0,8,null],"precipitation_probability":[0,75,null],
                  "weather_code":[0,61,2]}}
                """);
        Forecast request = parse("\"hour\":8");
        check(request.equals(new Forecast("杭州", 1, false, 8, 8)));
        String report = Weather.INSTANCE.hourly(data, request);
        check(report.contains("08:00") && report.contains("小雨") && report.contains("75%"));
        check(report.contains("4.0°C") && report.contains("2.0°C") && report.contains("8.0 km/h"));
        check(!report.contains("18.0") && !report.contains("09:00"));
        String range = Weather.INSTANCE.hourly(data, parse("\"hour\":8,\"endHour\":9"));
        check(range.contains("08:00") && range.contains("09:00"));
        String missing = Weather.INSTANCE.hourly(data, parse("\"hour\":9"));
        check(!missing.contains("降水") && !missing.contains("NaN"));
        check(Weather.INSTANCE.hourly(data, parse("\"hour\":10")).contains("暂无"));
        JSONObject midnight = new JSONObject("""
                {"daily":{"time":["2026-12-31","2027-01-01"]},
                 "hourly":{"time":["2026-12-31T22:00","2026-12-31T23:00",
                  "2027-01-01T00:00","2027-01-01T01:00","2027-01-01T02:00"],
                  "temperature_2m":[18,4,5,1,19],"apparent_temperature":[],
                  "wind_speed_10m":[],"precipitation_probability":[],"weather_code":[]}}
                """);
        Forecast overnight = parse("\"hour\":23,\"endHour\":1,\"overnight\":true");
        check(overnight.getOvernight());
        String night = Weather.INSTANCE.hourly(midnight, new Forecast("杭州", 0, false, 23, 1, true));
        check(night.contains("12-31 23:00") && night.contains("01-01 00:00"));
        check(night.contains("01-01 01:00") && !night.contains("02:00") && !night.contains("22:00"));
        try {
            new Forecast("杭州", 6, false, 23, 1, true);
            throw new AssertionError("Forecast ended outside the seven-day window");
        } catch (IllegalArgumentException expected) { checks++; }
        AssistantRouter router = AssistantRouter.INSTANCE;
        String change = "{\"action\":\"weather_city\",\"city\":\"上海\"}";
        Reply.WeatherRequest moved = (Reply.WeatherRequest) router.decode(change, overnight, "北京");
        check(moved.getSameQuestion());
        check(moved.getForecast().equals(new Forecast("上海", 1, false, 23, 1, true)));
        Reply.WeatherRequest local = (Reply.WeatherRequest) router.decode(
                change.replace("上海", "本地"), overnight, "北京");
        check(local.getForecast().getCity().equals("北京"));
        check(router.decode(change.replace("上海", "local"), overnight, "Beijing")
                .equals(new Reply.WeatherRequest(overnight.copy("Beijing", 1, false, 23, 1, true), false, true)));
        Reply.WeatherRequest empty = (Reply.WeatherRequest) router.decode(
                change.replace("上海", ""), overnight, "北京");
        check(empty.getForecast().getCity().isEmpty());
        try {
            router.decode(change, null, "北京");
            throw new AssertionError("No previous forecast to change");
        } catch (IllegalArgumentException expected) { checks++; }
        for (String bad : new String[]{"\"hour\":24", "\"hour\":-1", "\"hour\":8.5",
                "\"hour\":8,\"endHour\":10,\"overnight\":true", "\"overnight\":true",
                "\"hour\":10,\"endHour\":7", "\"endHour\":8"}) {
            try { parse(bad); throw new AssertionError(bad); }
            catch (IllegalArgumentException expected) { checks++; }
        }
        TestStrings.use(java.util.Locale.ENGLISH);
        String english = Weather.INSTANCE.hourly(data, request);
        check(english.contains("Light rain") && english.contains("Precipitation 75%"));
        check(english.contains("Feels like 2.0°C") && english.contains("Wind 8.0 km/h"));
        System.out.println(checks + " hourly checks passed");
    }
}
