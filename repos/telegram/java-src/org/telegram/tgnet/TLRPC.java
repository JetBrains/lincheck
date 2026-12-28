// STUB (bug hunt): not upstream code. The three TL types AnimatedFileDrawableStream and the stub FileLoader name;
// the real TLRPC.java (tens of thousands of lines of generated serialisation code) is not needed: the stream only
// passes the document around.
package org.telegram.tgnet;

public class TLRPC {
    public static abstract class Document {
    }

    public static class TL_document extends Document {
    }

    public static abstract class FileLocation {
    }

    public static class TL_fileLocationToBeDeprecated extends FileLocation {
    }
}
