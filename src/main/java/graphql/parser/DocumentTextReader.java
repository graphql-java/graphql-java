package graphql.parser;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;

/**
 * Behaves like the {@link StringReader} it wraps, but the parser can also take the whole text without copying it
 * through a reader, as long as nobody has read from it.
 */
@Internal
@NullMarked
public class DocumentTextReader extends Reader {

    private final StringReader delegate;
    private @Nullable String unreadText;

    public DocumentTextReader(String text) {
        this.delegate = new StringReader(text);
        this.unreadText = text;
    }

    /**
     * This consumes and closes the reader.
     *
     * @return the whole text, or null if this reader has been used before
     */
    public @Nullable String takeText() {
        String text = unreadText;
        if (text != null) {
            close();
        }
        return text;
    }

    @Override
    public int read() throws IOException {
        unreadText = null;
        return delegate.read();
    }

    @Override
    public int read(char[] buffer, int offset, int length) throws IOException {
        unreadText = null;
        return delegate.read(buffer, offset, length);
    }

    @Override
    public long skip(long count) throws IOException {
        unreadText = null;
        return delegate.skip(count);
    }

    @Override
    public boolean ready() throws IOException {
        return delegate.ready();
    }

    @Override
    public boolean markSupported() {
        return delegate.markSupported();
    }

    @Override
    public void mark(int readAheadLimit) throws IOException {
        delegate.mark(readAheadLimit);
    }

    @Override
    public void reset() throws IOException {
        delegate.reset();
    }

    @Override
    public void close() {
        unreadText = null;
        delegate.close();
    }
}
