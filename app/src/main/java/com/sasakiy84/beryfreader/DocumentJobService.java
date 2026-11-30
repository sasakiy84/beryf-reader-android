package com.sasakiy84.beryfreader;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;

public final class DocumentJobService extends JobService {
    static final int SEARCH = 104;
    static final int OCR = 105;
    private static final String BOOK = "book";
    private static final String RETRY = "retry";

    private final Map<Integer, Work> running = new HashMap<>();

    static boolean enqueue(Context context, int jobId, String bookId, boolean retry) {
        var info = new JobInfo.Builder(jobId, new ComponentName(context, DocumentJobService.class))
                .setMinimumLatency(0).setPersisted(true).build();
        var extras = new PersistableBundle();
        if (bookId != null) extras.putString(BOOK, bookId);
        if (retry) extras.putBoolean(RETRY, true);
        var item = new JobWorkItem.Builder().setExtras(extras).build();
        try {
            if (context.getSystemService(JobScheduler.class).enqueue(info, item) == JobScheduler.RESULT_SUCCESS) return true;
            Log.w("BeryfReader", "Could not schedule document processing: " + jobId);
        } catch (RuntimeException error) {
            Log.e("BeryfReader", "Could not schedule document processing", error);
        }
        return false;
    }

    @Override public boolean onStartJob(JobParameters params) {
        var app = (ReaderApp) getApplication();
        var work = new Work(app, params);
        running.put(params.getJobId(), work);
        work.future = (params.getJobId() == OCR ? app.ocrJobs : app.indexJobs).submit(work);
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        var work = running.remove(params.getJobId());
        if (work != null) work.future.cancel(true);
        return true;
    }

    @Override public void onDestroy() {
        for (Work work : running.values()) work.future.cancel(true);
        running.clear();
        super.onDestroy();
    }

    private final class Work implements Runnable {
        private final ReaderApp app;
        private final JobParameters params;
        private Future<?> future;

        Work(ReaderApp app, JobParameters params) {
            this.app = app;
            this.params = params;
        }

        @Override public void run() {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    JobWorkItem item = params.dequeueWork();
                    if (item == null) return;
                    process(item.getExtras());
                    if (!Thread.currentThread().isInterrupted()) params.completeWork(item);
                }
            } catch (CancellationException ignored) {
                // The scheduler returns the unfinished item on the next run.
            } catch (RuntimeException | OutOfMemoryError error) {
                if (!Thread.currentThread().isInterrupted()) {
                    Log.e("BeryfReader", "Document job will be retried", error);
                    getMainExecutor().execute(() -> {
                        if (running.get(params.getJobId()) == this) jobFinished(params, true);
                    });
                }
            } finally {
                getMainExecutor().execute(() -> running.remove(params.getJobId(), this));
            }
        }

        private void process(PersistableBundle extras) {
            String bookId = extras.getString(BOOK);
            if (bookId != null) {
                DocumentStore.Book book = app.books.find(bookId);
                if (book != null) processBook(book, extras.getBoolean(RETRY));
                else if (params.getJobId() == SEARCH && !app.books.contains(bookId)) app.searchIndexer.removeBook(bookId);
                return;
            }
            if (params.getJobId() == SEARCH) app.searchIndexer.removeMissingBooks();
            for (DocumentStore.Book book : app.books.list()) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                processBook(book, false);
            }
        }

        private void processBook(DocumentStore.Book book, boolean retry) {
            if (params.getJobId() == OCR) app.recognizeBook(book, retry);
            else app.searchIndexer.refreshBook(book);
        }
    }
}
