package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.List;

final class ReplaySeries {
    final List<Bar> bars;
    private final NewsTimeline timeline;
    private final double[][] technical;
    private final int[] consecutive;

    ReplaySeries(boolean crypto, List<Bar> bars, NewsTimeline timeline) {
        this.bars = bars;
        this.timeline = timeline;
        technical = new double[bars.size()][];
        consecutive = new int[bars.size()];
        if (!bars.isEmpty()) consecutive[0] = 1;
        for (int i = 1; i < bars.size(); i++) {
            long previous = bars.get(i - 1).at;
            long expected = crypto ? previous + Market.HOUR : Sessions.nextClose(previous);
            consecutive[i] = bars.get(i).at == expected ? consecutive[i - 1] + 1 : 1;
        }
    }

    boolean hasTarget(int reference, Horizon horizon, int limit) {
        int target = reference + horizon.bars;
        return target <= limit && consecutive[target] >= 29 + horizon.bars;
    }

    double[] inputs(int reference, NewsTimeline.Signal news) {
        if (technical[reference] == null) technical[reference] = LearningModel.inputs(bars, reference, 0);
        double[] features = technical[reference].clone();
        features[LearningModel.NEWS] = news.value;
        return features;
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
