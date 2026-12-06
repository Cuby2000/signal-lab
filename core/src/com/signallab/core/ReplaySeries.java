package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.List;

final class ReplaySeries {
    final List<Bar> bars;
    private final NewsTimeline timeline;
    private final double[][] technical;
    private final int[] consecutive;
    private final int[] featureWindow;
    private final boolean minute;

    ReplaySeries(boolean crypto, List<Bar> bars, NewsTimeline timeline) {
        this(crypto, false, bars, timeline);
    }

    ReplaySeries(boolean crypto, boolean minute, List<Bar> bars, NewsTimeline timeline) {
        this(crypto ? (minute ? Market.MINUTE : Market.HOUR) : 0, bars, timeline);
    }

    ReplaySeries(long step, List<Bar> bars, NewsTimeline timeline) {
        this.bars = bars;
        this.timeline = timeline;
        this.minute = step == Market.MINUTE;
        technical = new double[bars.size()][];
        consecutive = new int[bars.size()];
        featureWindow = new int[bars.size()];
        if (!bars.isEmpty()) {
            consecutive[0] = 1;
            featureWindow[0] = 1;
        }
        for (int i = 1; i < bars.size(); i++) {
            long previous = bars.get(i - 1).at;
            long expected = step > 0 ? previous + step : Sessions.nextClose(previous);
            Bar bar = bars.get(i);
            // A discontinuity at an equity open can be an unadjusted corporate action.
            double gap = step > 0 ? 0 : Math.abs(Math.log(bar.open / bars.get(i - 1).close));
            boolean follows = bar.at == expected;
            consecutive[i] = follows ? consecutive[i - 1] + 1 : 1;
            featureWindow[i] = follows && gap < 0.35 ? featureWindow[i - 1] + 1 : 1;
        }
    }

    boolean hasTarget(int reference, Horizon horizon, int limit) {
        int target = reference + horizon.bars;
        return target <= limit && featureWindow[reference] >= 29 && featureWindow[target] > horizon.bars;
    }

    double[] inputs(int reference, NewsTimeline.Signal news) {
        double[] features = technicalAt(reference).clone();
        features[LearningModel.NEWS] = news.value;
        features[LearningModel.EVENT] = news.event;
        return features;
    }

    double[] technicalAt(int reference) {
        if (technical[reference] == null) technical[reference] = LearningModel.inputs(bars, reference, 0, minute);
        return technical[reference];
    }

    boolean continuousAtEnd() {
        return bars.size() > LearningModel.WARMUP && featureWindow[bars.size() - 1] >= 29;
    }

    int atOrAfter(long time) {
        int low = 0, high = bars.size();
        while (low < high) {
            int mid = (low + high) / 2;
            if (bars.get(mid).at < time) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    NewsTimeline.Signal newsAt(int reference, Horizon horizon) {
        return timeline.knownAt(horizon, bars.get(reference).at);
    }

    double[] graphThrough(int reference) {
        int start = Math.max(0, reference - 19);
        double[] graph = new double[reference - start + 1];
        double anchor = bars.get(reference).close;
        for (int i = start; i <= reference; i++) graph[i - start] = 100 * (bars.get(i).close / anchor - 1);
        return graph;
    }
}
