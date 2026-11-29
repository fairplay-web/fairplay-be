package com.fairplay.rag.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;
import com.fairplay.rag.service.RagDocumentReader.PageText;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class RagPdfReader {
    private static final int MAX_PDF_BYTES = 10 * 1024 * 1024;
    private static final int MAX_PDF_PAGES = 100;
    private final LocalFileStore localFileStore;

    List<PageText> readPages(String fileKey, int maxCharacters) {
        try (var input = RagIndexCancellation.interruptible(localFileStore.open(fileKey))) {
            byte[] bytes = input.readNBytes(MAX_PDF_BYTES + 1);
            if (bytes.length > MAX_PDF_BYTES) throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
            try (var document = Loader.loadPDF(bytes)) {
                if (document.getNumberOfPages() > MAX_PDF_PAGES)
                    throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
                if (document.isEncrypted()) throw new DocumentFailure(FailureCode.INVALID_TEXT);
                var writer = new PageTextWriter(maxCharacters);
                var stripper = new PDFTextStripper() {
                    @Override
                    protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
                        RagIndexCancellation.checkInterrupted();
                        super.processOperator(operator, operands);
                    }

                    @Override
                    protected void writePage() throws IOException {
                        RagIndexCancellation.checkInterrupted();
                        super.writePage();
                        writer.finishPage(getCurrentPageNo());
                    }
                };
                stripper.setSortByPosition(true);
                stripper.setLineSeparator("\n");
                stripper.setPageEnd("");
                stripper.writeText(document, writer);
                if (writer.pages.isEmpty()) throw new DocumentFailure(FailureCode.EMPTY_TEXT);
                return List.copyOf(writer.pages);
            }
        } catch (IOException | ApiException failure) {
            throw new DocumentFailure(FailureCode.INVALID_TEXT, failure);
        }
    }

    private static class PageTextWriter extends Writer {
        private final List<PageText> pages = new ArrayList<>();
        private final StringBuilder currentPage = new StringBuilder();
        private int remainingCharacters;

        PageTextWriter(int maxCharacters) {
            remainingCharacters = maxCharacters;
        }

        @Override
        public void write(char[] characters, int offset, int length) {
            RagIndexCancellation.checkInterrupted();
            if (length > remainingCharacters) throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
            remainingCharacters -= length;
            currentPage.append(characters, offset, length);
        }

        void finishPage(int pageNumber) {
            String content = currentPage.toString().strip();
            if (!content.isEmpty()) pages.add(new PageText(pageNumber, content));
            currentPage.setLength(0);
        }

        @Override public void flush() {}
        @Override public void close() {}
    }
}
