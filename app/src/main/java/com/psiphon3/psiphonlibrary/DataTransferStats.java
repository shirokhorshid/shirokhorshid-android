/*
 * Copyright (c) 2016, Psiphon Inc.
 * All rights reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package com.psiphon3.psiphonlibrary;

import android.os.Parcel;
import android.os.Parcelable;
import android.os.SystemClock;
import java.util.ArrayList;

public class DataTransferStats {
    // Singleton pattern

    private static DataTransferStatsForService m_dataTransferStatsForService;
    private static DataTransferStatsForUI m_dataTransferStatsForUI;

    public Object clone() throws CloneNotSupportedException {
        throw new CloneNotSupportedException();
    }

    public static synchronized DataTransferStatsForService getDataTransferStatsForService() {
        if (m_dataTransferStatsForService == null) {
            m_dataTransferStatsForService = new DataTransferStatsForService(SystemClock::elapsedRealtime);
        }
        return m_dataTransferStatsForService;
    }

    public static synchronized DataTransferStatsForUI getDataTransferStatsForUI() {
        if (m_dataTransferStatsForUI == null) {
            m_dataTransferStatsForUI = new DataTransferStatsForUI(SystemClock::elapsedRealtime);
        }
        return m_dataTransferStatsForUI;
    }

    interface Clock {
        long elapsedRealtime();
    }

    public static abstract class DataTransferStatsBase {
        protected final Clock clock;
        private static final long SLOW_BUCKET_PERIOD_MILLISECONDS = 5 * 60 * 1000;
        private static final long FAST_BUCKET_PERIOD_MILLISECONDS = 1000;
        private static final int SLOW_BUCKET_COUNT = 24 * 60 / 5;
        private static final int FAST_BUCKET_COUNT = 5 * 60;

        protected static class Bucket implements Parcelable {
            public long m_bytesSent = 0;
            public long m_bytesReceived = 0;

            protected Bucket() {

            }

            protected Bucket(Parcel in) {
                m_bytesSent = in.readLong();
                m_bytesReceived = in.readLong();
            }

            @Override
            public int describeContents() {
                return 0;
            }

            @Override
            public void writeToParcel(Parcel dest, int flags) {
                dest.writeLong(m_bytesSent);
                dest.writeLong(m_bytesReceived);
            }

            public static final Creator<Bucket> CREATOR = new Creator<Bucket>() {
                @Override
                public Bucket createFromParcel(Parcel in) {
                    return new Bucket(in);
                }

                @Override
                public Bucket[] newArray(int size) {
                    return new Bucket[size];
                }
            };
        }

        protected long m_connectedTime;
        protected long m_totalBytesSent;
        protected long m_totalBytesReceived;
        protected ArrayList<Bucket> m_slowBuckets;
        protected long m_slowBucketsLastStartTime;
        protected ArrayList<Bucket> m_fastBuckets;
        protected long m_fastBucketsLastStartTime;

        private DataTransferStatsBase(Clock clock) {
            this.clock = clock;
            m_totalBytesSent = 0;
            m_totalBytesReceived = 0;

            stop();
        }

        public synchronized void stop() {
            m_connectedTime = 0;
            resetBytesTransferred();
        }

        protected void resetBytesTransferred() {
            long now = clock.elapsedRealtime();
            m_slowBucketsLastStartTime = bucketStartTime(now, SLOW_BUCKET_PERIOD_MILLISECONDS);
            m_slowBuckets = newBuckets(SLOW_BUCKET_COUNT);
            m_fastBucketsLastStartTime = bucketStartTime(now, FAST_BUCKET_PERIOD_MILLISECONDS);
            m_fastBuckets = newBuckets(FAST_BUCKET_COUNT);
        }

        private long bucketStartTime(long now, long period) {
            return period * (now / period);
        }

        private ArrayList<Bucket> newBuckets(int count) {
            ArrayList<Bucket> buckets = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                buckets.add(new Bucket());
            }
            return buckets;
        }

        private void shiftBuckets(long diff, long period, ArrayList<Bucket> buckets) {
            // The last bucket already represents the current interval. Advance only
            // by crossed boundaries, capped at one full window after a long idle.
            int count = (int) Math.min(diff / period, buckets.size());
            buckets.subList(0, count).clear();
            for (int i = 0; i < count; i++) {
                buckets.add(new Bucket());
            }
        }

        protected void manageBuckets() {
            long now = clock.elapsedRealtime();

            long diff = now - m_slowBucketsLastStartTime;
            if (diff >= SLOW_BUCKET_PERIOD_MILLISECONDS) {
                shiftBuckets(diff, SLOW_BUCKET_PERIOD_MILLISECONDS, m_slowBuckets);
                m_slowBucketsLastStartTime = bucketStartTime(now, SLOW_BUCKET_PERIOD_MILLISECONDS);
            }

            diff = now - m_fastBucketsLastStartTime;
            if (diff >= FAST_BUCKET_PERIOD_MILLISECONDS) {
                shiftBuckets(diff, FAST_BUCKET_PERIOD_MILLISECONDS, m_fastBuckets);
                m_fastBucketsLastStartTime = bucketStartTime(now, FAST_BUCKET_PERIOD_MILLISECONDS);
            }
        }
    }

    public static class DataTransferStatsForService extends DataTransferStatsBase {
        DataTransferStatsForService(Clock clock) {
            super(clock);
        }

        public synchronized void startSession() {
            resetBytesTransferred();
        }

        public synchronized void startConnected() {
            m_connectedTime = clock.elapsedRealtime();
        }

        public synchronized void addBytesSent(long bytes) {
            m_totalBytesSent += bytes;

            manageBuckets();
            addSentToBuckets(bytes);
        }

        public synchronized void addBytesReceived(long bytes) {
            m_totalBytesReceived += bytes;

            manageBuckets();
            addReceivedToBuckets(bytes);
        }

        private void addSentToBuckets(long bytes) {
            m_slowBuckets.get(m_slowBuckets.size() - 1).m_bytesSent += bytes;
            m_fastBuckets.get(m_fastBuckets.size() - 1).m_bytesSent += bytes;
        }

        private void addReceivedToBuckets(long bytes) {
            m_slowBuckets.get(m_slowBuckets.size() - 1).m_bytesReceived += bytes;
            m_fastBuckets.get(m_fastBuckets.size() - 1).m_bytesReceived += bytes;
        }
    }

    public static class DataTransferStatsForUI extends DataTransferStatsBase {
        DataTransferStatsForUI(Clock clock) {
            super(clock);
        }

        private ArrayList<Long> getSentSeries(ArrayList<Bucket> buckets) {
            ArrayList<Long> series = new ArrayList<>();
            for (int i = 0; i < buckets.size(); i++) {
                series.add(buckets.get(i).m_bytesSent);
            }
            return series;
        }

        private ArrayList<Long> getReceivedSeries(ArrayList<Bucket> buckets) {
            ArrayList<Long> series = new ArrayList<>();
            for (int i = 0; i < buckets.size(); i++) {
                series.add(buckets.get(i).m_bytesReceived);
            }
            return series;
        }

        private long lastSampleDuration;

        // Capture the elapsed time with the traffic sample, even when Stats is offscreen.
        // If the service stops sending updates, the displayed duration must stop as well.
        synchronized void setConnectionStart(long start) {
            m_connectedTime = start;
            lastSampleDuration = getElapsedTime();
        }

        public synchronized long getSampleDuration() {
            return m_connectedTime == 0 ? 0 : lastSampleDuration;
        }

        public synchronized long getElapsedTime() {
            // A connection state can arrive before the first stats bundle.
            return m_connectedTime == 0 ? 0 : clock.elapsedRealtime() - m_connectedTime;
        }

        public synchronized long getTotalBytesSent() {
            return this.m_totalBytesSent;
        }

        public synchronized long getTotalBytesReceived() {
            return this.m_totalBytesReceived;
        }

        public synchronized ArrayList<Long> getSlowSentSeries() {
            manageBuckets();
            return getSentSeries(this.m_slowBuckets);
        }

        public synchronized ArrayList<Long> getSlowReceivedSeries() {
            manageBuckets();
            return getReceivedSeries(this.m_slowBuckets);
        }

        public synchronized ArrayList<Long> getFastSentSeries() {
            manageBuckets();
            return getSentSeries(this.m_fastBuckets);
        }

        public synchronized ArrayList<Long> getFastReceivedSeries() {
            manageBuckets();
            return getReceivedSeries(this.m_fastBuckets);
        }
    }
}
