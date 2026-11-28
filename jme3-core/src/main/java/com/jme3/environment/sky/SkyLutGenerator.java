/* Copyright (c) 2026 jMonkeyEngine. All rights reserved.
 * Multiple-scattering closure follows Sebastien Hillaire's MIT reference:
 * Copyright (c) 2020 Epic Games, Inc. See licenses/sky-atmosphere.txt.
 */
package com.jme3.environment.sky;

import com.jme3.math.Vector3f;
import java.util.concurrent.CancellationException;

/**
 * Deterministic CPU implementation of spherical optical integration and Hillaire's
 * isotropic higher-order scattering closure. Used both by runtime graph passes and
 * offline tools. Generation is expensive; run offline or on a loading thread.
 * There is no sun or camera state in these global optical tables.
 */
public final class SkyLutGenerator {
    private SkyLutGenerator() {
    }

    public static SkyLutAsset generate(AtmosphereSettings settings) {
        AtmosphereSettings air = settings.clone();
        return new SkyLutAsset(air, generateTransmittance(air), generateMultiScattering(air));
    }

    /** Top-atmosphere distance or -1 when the ray misses the sphere. */
    static double sphere(double radius, double mu, double target) {
        double discriminant = radius * radius * (mu * mu - 1) + target * target;
        return discriminant < 0 ? -1 : -radius * mu + Math.sqrt(discriminant);
    }

    static double ground(double radius, double mu, double target) {
        double discriminant = radius * radius * (mu * mu - 1) + target * target;
        return mu >= 0 || discriminant < 0 ? -1 : -radius * mu - Math.sqrt(discriminant);
    }

    private static double component(Vector3f value, int channel) {
        return channel == 0 ? value.x : channel == 1 ? value.y : value.z;
    }

    private static void medium(AtmosphereSettings air, double altitude, double[] extinction, double[] scattering) {
        double rayleigh = Math.exp(-Math.max(0, altitude) / air.getRayleighScaleHeight());
        double mie = Math.exp(-Math.max(0, altitude) / air.getMieScaleHeight());
        double ozone = Math.max(0, 1 - Math.abs(altitude - air.getOzoneCenterHeight()) / air.getOzoneWidth());
        for (int c = 0; c < 3; c++) {
            scattering[c] = component(air.getRayleighScattering(), c) * rayleigh + air.getMieScattering() * mie;
            extinction[c] = scattering[c] + air.getMieAbsorption() * mie
                    + component(air.getOzoneAbsorption(), c) * ozone;
        }
    }

    /** Beer-Lambert attenuation to space, including opaque planetary shadow. */
    public static double[] transmittance(AtmosphereSettings air, double radius, double mu) {
        return transmittance(air, radius, mu, true);
    }

    private static double[] transmittance(AtmosphereSettings air, double radius, double mu, boolean planetaryShadow) {
        double bottom = air.getPlanetRadius();
        if (planetaryShadow && ground(radius, mu, bottom) >= 0) {
            return new double[3];
        }
        double top = bottom + air.getAtmosphereHeight();
        if (radius > top) {
            double delta = radius * radius * (mu * mu - 1) + top * top;
            double entry = delta < 0 ? -1 : -radius * mu - Math.sqrt(delta);
            if (entry <= 0) {
                return new double[]{1, 1, 1};
            }
            mu = (radius * mu + entry) / top;
            radius = top;
        }
        double distance = Math.max(0, sphere(radius, mu, top));
        int samples = air.getTransmittanceSamples();
        double[] optical = new double[3];
        double[] extinction = new double[3];
        double[] scattering = new double[3];
        for (int i = 0; i < samples; i++) {
            double start = i / (double) samples;
            double end = (i + 1) / (double) samples;
            start *= start;
            end *= end;
            double step = (end - start) * distance;
            double t = (start + end) * 0.5 * distance;
            double height = Math.sqrt(radius * radius + t * t + 2 * radius * mu * t) - bottom;
            medium(air, height, extinction, scattering);
            for (int c = 0; c < 3; c++) {
                optical[c] += extinction[c] * step;
            }
        }
        for (int c = 0; c < 3; c++) {
            optical[c] = Math.exp(-optical[c]);
        }
        return optical;
    }

    public static float[] generateTransmittance(AtmosphereSettings air) {
        int width = air.getTransmittanceWidth();
        int height = air.getTransmittanceHeight();
        double bottom = air.getPlanetRadius();
        double top = bottom + air.getAtmosphereHeight();
        double horizon = Math.sqrt(top * top - bottom * bottom);
        float[] data = new float[width * height * 4];
        for (int y = 0; y < height; y++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Atmosphere generation cancelled");
            }
            double rho = y / (double) (height - 1) * horizon;
            double radius = Math.sqrt(rho * rho + bottom * bottom);
            for (int x = 0; x < width; x++) {
                double minimum = top - radius;
                double distance = minimum + x / (double) (width - 1) * (rho + horizon - minimum);
                double mu = distance < 1e-8 ? 1 : (top * top - radius * radius - distance * distance) / (2 * radius * distance);
                // This parameterization contains only rays reaching space. Do not
                // turn its tangent boundary black because of sphere roundoff.
                double[] value = transmittance(air, radius, Math.max(-1, Math.min(1, mu)), false);
                int offset = (y * width + x) * 4;
                for (int c = 0; c < 3; c++) {
                    data[offset + c] = (float) value[c];
                }
                data[offset + 3] = 1;
            }
        }
        return data;
    }

    public static float[] generateMultiScattering(AtmosphereSettings air) {
        int size = air.getMultiScatteringSize();
        int directions = air.getMultiScatteringSamples();
        int samples = air.getScatteringSamples();
        double bottom = air.getPlanetRadius();
        double top = bottom + air.getAtmosphereHeight();
        float[] data = new float[size * size * 4];
        double[] extinction = new double[3];
        double[] scattering = new double[3];
        for (int y = 0; y < size; y++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Atmosphere generation cancelled");
            }
            double radius = bottom + Math.max(0.001, y / (double) (size - 1) * air.getAtmosphereHeight());
            for (int x = 0; x < size; x++) {
                double sunY = 2 * x / (double) (size - 1) - 1;
                double sunX = Math.sqrt(Math.max(0, 1 - sunY * sunY));
                double[] luminance = new double[3];
                double[] feedback = new double[3];
                for (int ray = 0; ray < directions; ray++) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new CancellationException("Atmosphere generation cancelled");
                    }
                    double dy = 1 - 2 * (ray + 0.5) / directions;
                    double phi = ray * 2.399963229728653;
                    double dx = Math.cos(phi) * Math.sqrt(1 - dy * dy);
                    double distance = sphere(radius, dy, top);
                    double hitGround = ground(radius, dy, bottom);
                    if (hitGround >= 0) {
                        distance = Math.min(distance, hitGround);
                    }
                    double[] throughput = {1, 1, 1};
                    for (int i = 0; i < samples; i++) {
                        double start = i / (double) samples;
                        double end = (i + 1) / (double) samples;
                        start *= start;
                        end *= end;
                        double step = (end - start) * distance;
                        double t = (start + end) * 0.5 * distance;
                        double sampleRadius = Math.sqrt(radius * radius + t * t + 2 * radius * dy * t);
                        double sunMu = (dx * t * sunX + (radius + dy * t) * sunY) / sampleRadius;
                        double[] toSun = transmittance(air, sampleRadius, sunMu);
                        medium(air, sampleRadius - bottom, extinction, scattering);
                        for (int c = 0; c < 3; c++) {
                            double segment = Math.exp(-extinction[c] * step);
                            double integral = extinction[c] > 1e-12 ? (1 - segment) / extinction[c] : step;
                            double weight = throughput[c] * scattering[c] * integral / directions;
                            luminance[c] += weight * toSun[c] / (4 * Math.PI);
                            feedback[c] += weight;
                            throughput[c] *= segment;
                        }
                    }
                    if (hitGround >= 0) {
                        double sunMu = (dx * distance * sunX + (radius + dy * distance) * sunY) / bottom;
                        double[] toSun = transmittance(air, bottom + 0.001, sunMu);
                        for (int c = 0; c < 3; c++) {
                            luminance[c] += throughput[c] * component(air.getGroundAlbedo(), c)
                                    * toSun[c] * Math.max(0, sunMu) / (Math.PI * directions);
                        }
                    }
                }
                int offset = (y * size + x) * 4;
                for (int c = 0; c < 3; c++) {
                    data[offset + c] = (float) (luminance[c] / Math.max(0.001, 1 - feedback[c]));
                }
                data[offset + 3] = 1;
            }
        }
        return data;
    }
}
