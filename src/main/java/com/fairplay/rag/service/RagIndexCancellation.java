package com.fairplay.rag.service;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CancellationException;

final class RagIndexCancellation {
    private RagIndexCancellation() {}

    static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted())
            throw new CancellationException("RAG 자료 준비가 중단되었습니다.");
    }

    static InputStream interruptible(InputStream input) {
        return new FilterInputStream(input) {
            @Override
            public int read() throws IOException {
                checkInterrupted();
                return super.read();
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                checkInterrupted();
                return in.read(bytes, offset, length);
            }

            @Override
            public long skip(long count) throws IOException {
                checkInterrupted();
                return super.skip(count);
            }
        };
    }
}
