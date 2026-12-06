package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.List;
import java.util.Collections;

final class ReplaySeries {
    final List<Bar> bars;
    private final NewsTimeline timeline;
    private final double[][] technical;
    private final int[] consecutive;
    private final int[] featureWindow;
    private final boolean minute;
    private final long step;
    private final List<Bar> leader;

    ReplaySeries(boolean crypto, List<Bar> bars, NewsTimeline timeline) {
        this(crypto, false, bars, timeline);
    }

    ReplaySeries(boolean crypto, boolean minute, List<Bar> bars, NewsTimeline timeline) {
        this(crypto ? (minute ? Market.MINUTE : Market.HOUR) : 0, bars, timeline);
    }

    ReplaySeries(long step, List<Bar> bars, NewsTimeline timeline) {
        this(step, bars, timeline, Collections.emptyList());
    }

    ReplaySeries(long step, List<Bar> bars, NewsTimeline timeline, List<Bar> leader) {
        this.bars = bars;
        this.timeline = timeline;
        this.minute = step == Market.MINUTE;
        this.step = step;
        this.leader = leader;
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
        return target <= limit && featureWindow[reference] >= 29 && consecutive[target] > horizon.bars;
    }

    boolean continuousTarget(int reference, Horizon horizon) {
        return featureWindow[reference + horizon.bars] > horizon.bars;
    }

    double[] inputs(int reference, NewsTimeline.Signal news) {
        double[] features = technicalAt(reference).clone();
        features[LearningModel.NEWS] = news.value;
        features[LearningModel.EVENT] = news.event;
        return features;
    }

    double[] technicalAt(int reference) {
        if (technical[reference] == null) {
            double[] features = LearningModel.inputs(bars, reference, 0, minute);
            features[LearningModel.LEADER] = leaderSignal(leader, bars.get(reference).at, step);
            technical[reference] = features;
        }
        return technical[reference];
    }

    static double leaderSignal(List<Bar> leader, long cutoff, long step) {
        int low = 0, end = leader.size();
        while (low < end) {
            int mid = (low + end) >>> 1;
            if (leader.get(mid).at < cutoff) low = mid + 1;
            else end = mid;
        }
        int newest = low - 1;
        if (newest < 4) return 0;
        Bar current = leader.get(newest);
        Bar earlier = leader.get(newest - 4);
        if (step > 0) {
            if (cutoff - current.at > 2 * step || current.at - earlier.at != 4 * step) return 0;
        } else {
            if (Sessions.nextClose(current.at) != cutoff) return 0;
            for (int i = newest - 4; i < newest; i++) {
                if (Sessions.nextClose(leader.get(i).at) != leader.get(i + 1).at) return 0;
            }
        }
        double variation = 0;
        for (int i = newest - 3; i <= newest; i++) {
            double change = Math.log(leader.get(i).close / leader.get(i - 1).close);
            variation += change * change;
        }
        return Math.tanh(Math.log(current.close / earlier.close) / Math.max(0.0001, 2 * Math.sqrt(variation)));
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
