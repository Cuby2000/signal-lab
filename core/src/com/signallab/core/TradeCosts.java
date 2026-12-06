package com.signallab.core;

final class TradeCosts {
    static final double POSITION_FRACTION = 0.18;
    static final int MAX_POSITIONS = 5;

    private TradeCosts() {}

    static double fee(Market market) { return market.crypto() ? 0.001 : 0.0001; }
    static double spread(Market market) { return market.crypto() ? 0.00025 : 0.00015; }
    static double slippage(Market market) { return market.crypto() ? 0.0002 : 0.0001; }

    static double entry(Market market, int side, double price, double spread) {
        return price * (1 + side * (spread + slippage(market)));
    }

    static double exit(Market market, int side, double price, double spread) {
        return price * (1 - side * (spread + slippage(market)));
    }

    static double collateral(double cash, double equity, Market market) {
        return Math.min(cash / (1 + fee(market)), equity * POSITION_FRACTION);
    }

    static double value(double collateral, double units, int side, double entry, double exit) {
        return Math.max(0, collateral + units * side * (exit - entry));
    }

    static double closeFee(Market market, double value, double units, double price) {
        return Math.min(value, units * price * fee(market));
    }

    static double net(Market market, int side, double entryPrice, double entrySpread, double exitPrice, double exitSpread) {
        double fill = entry(market, side, entryPrice, entrySpread);
        double units = 1 / fill;
        double value = value(1, units, side, fill, exit(market, side, exitPrice, exitSpread));
        return (value - closeFee(market, value, units, exitPrice)) / (1 + fee(market)) - 1;
    }
}
