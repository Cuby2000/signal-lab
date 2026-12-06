package com.signallab.core;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

final class Sessions {
    static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    static final long PUBLICATION_GRACE = 18 * 60_000L;
    private static final LocalDate CARTER_MOURNING = LocalDate.of(2025, 1, 9);

    private Sessions() {}

    static LocalDate date(long time) {
        return Instant.ofEpochMilli(time).atZone(NEW_YORK).toLocalDate();
    }

    static long nextClose(long time) {
        LocalDate day = date(time);
        while (!isSession(day) || close(day) <= time) day = day.plusDays(1);
        return close(day);
    }

    static long completedClose(long time) {
        LocalDate day = date(time);
        while (!isSession(day) || close(day) + PUBLICATION_GRACE > time) day = day.minusDays(1);
        return close(day);
    }

    static long open(LocalDate day) {
        return day.atTime(9, 30).atZone(NEW_YORK).toInstant().toEpochMilli();
    }

    static long close(LocalDate day) {
        LocalDate thanksgiving = weekday(day.getYear(), 11, DayOfWeek.THURSDAY, 4);
        boolean early = day.equals(thanksgiving.plusDays(1))
            || (day.getMonthValue() == 7 && day.getDayOfMonth() == 3)
            || (day.getMonthValue() == 12 && day.getDayOfMonth() == 24);
        return day.atTime(LocalTime.of(early ? 13 : 16, 0)).atZone(NEW_YORK)
            .toInstant().toEpochMilli();
    }

    static boolean isSession(LocalDate day) {
        DayOfWeek weekday = day.getDayOfWeek();
        if (weekday == DayOfWeek.SATURDAY || weekday == DayOfWeek.SUNDAY) return false;
        int year = day.getYear();
        LocalDate newYear = LocalDate.of(year, 1, 1);
        if (newYear.getDayOfWeek() == DayOfWeek.SUNDAY) newYear = newYear.plusDays(1);

        return !day.equals(CARTER_MOURNING) && !day.equals(newYear)
            && !day.equals(weekday(year, 1, DayOfWeek.MONDAY, 3))
            && !day.equals(weekday(year, 2, DayOfWeek.MONDAY, 3))
            && !day.equals(easter(year).minusDays(2))
            && !day.equals(LocalDate.of(year, 5, 31).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)))
            && !(year >= 2022 && day.equals(observed(year, 6, 19)))
            && !day.equals(observed(year, 7, 4))
            && !day.equals(weekday(year, 9, DayOfWeek.MONDAY, 1))
            && !day.equals(weekday(year, 11, DayOfWeek.THURSDAY, 4))
            && !day.equals(observed(year, 12, 25));
    }

    private static LocalDate weekday(int year, int month, DayOfWeek day, int ordinal) {
        return LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(ordinal, day));
    }

    private static LocalDate observed(int year, int month, int date) {
        LocalDate day = LocalDate.of(year, month, date);
        if (day.getDayOfWeek() == DayOfWeek.SATURDAY) return day.minusDays(1);
        if (day.getDayOfWeek() == DayOfWeek.SUNDAY) return day.plusDays(1);
        return day;
    }

    private static LocalDate easter(int year) {
        int cycle = year % 19;
        int century = year / 100;
        int remainder = year % 100;
        int leapCenturies = century / 4;
        int correction = (century + 8) / 25;
        int epact = (19 * cycle + century - leapCenturies - (century - correction + 1) / 3 + 15) % 30;
        int weekday = (32 + 2 * (century % 4) + 2 * (remainder / 4) - epact - remainder % 4) % 7;
        int adjustment = (cycle + 11 * epact + 22 * weekday) / 451;
        int days = epact + weekday - 7 * adjustment + 114;
        return LocalDate.of(year, days / 31, days % 31 + 1);
    }
}
