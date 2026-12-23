package com.cyprusopen.places.nature;

import java.util.List;

/**
 * Where to look for photos of a site: a circle around the whole trail route (or the point of another site), and
 * the distance from the route itself.
 *
 * @param reach distance from the centre to the farthest point of the route, in metres
 */
record SearchArea(double latitude, double longitude, double reach, List<List<double[]>> lines) {
    private static final double METRES_PER_DEGREE = 111_195;

    static SearchArea of(NatureSnapshot.Site site) {
        var lines = site.route().isEmpty()
                ? List.of(List.of(new double[] {site.latitude(), site.longitude()})) : site.route();
        double south = 90;
        double north = -90;
        double west = 180;
        double east = -180;
        for (var line : lines) {
            for (var point : line) {
                south = Math.min(south, point[0]);
                north = Math.max(north, point[0]);
                west = Math.min(west, point[1]);
                east = Math.max(east, point[1]);
            }
        }
        var centre = new double[] {(south + north) / 2, (west + east) / 2};
        double reach = 0;
        for (var line : lines) for (var point : line) reach = Math.max(reach, toSegment(centre, point, point));
        return new SearchArea(centre[0], centre[1], reach, lines);
    }

    /** Metres from the point to the nearest part of the route. */
    double distance(double latitude, double longitude) {
        var point = new double[] {latitude, longitude};
        double nearest = Double.MAX_VALUE;
        for (var line : lines) {
            for (int i = 0; i < line.size(); i++) {
                nearest = Math.min(nearest, toSegment(point, line.get(Math.max(0, i - 1)), line.get(i)));
            }
        }
        return nearest;
    }

    /** On a flat map around the point, accurate enough for a few kilometres. */
    private static double toSegment(double[] point, double[] start, double[] end) {
        double scale = Math.cos(Math.toRadians(point[0]));
        double x = (start[1] - point[1]) * scale;
        double y = start[0] - point[0];
        double dx = (end[1] - start[1]) * scale;
        double dy = end[0] - start[0];
        double squared = dx * dx + dy * dy;
        double t = squared == 0 ? 0 : Math.clamp(-(x * dx + y * dy) / squared, 0, 1);
        return Math.hypot(x + t * dx, y + t * dy) * METRES_PER_DEGREE;
    }
}
