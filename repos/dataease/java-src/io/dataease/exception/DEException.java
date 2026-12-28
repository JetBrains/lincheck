package io.dataease.exception;

// STUB (bug hunt): the upstream class (sdk/common/.../exception/DEException.java) gets its accessors from Lombok
// (@Data, @Accessors(chain = true)); hunt-javac runs javac with -proc:none. This stub keeps the public constructor
// and the fields with the accessors Lombok would generate; the static factory helpers are left out (unused by the
// tested code).
public class DEException extends RuntimeException {
    private int code;
    private String msg;
    private ErrorCategory category;
    private String messageKey;
    private Object[] args;
    private Object errorData;

    public DEException(int code, String msg) {
        super(msg);
        this.code = code;
        this.msg = msg;
    }

    public int getCode() { return code; }
    public DEException setCode(int code) { this.code = code; return this; }
    public String getMsg() { return msg; }
    public DEException setMsg(String msg) { this.msg = msg; return this; }
    public ErrorCategory getCategory() { return category; }
    public DEException setCategory(ErrorCategory category) { this.category = category; return this; }
    public String getMessageKey() { return messageKey; }
    public DEException setMessageKey(String messageKey) { this.messageKey = messageKey; return this; }
    public Object[] getArgs() { return args; }
    public DEException setArgs(Object[] args) { this.args = args; return this; }
    public Object getErrorData() { return errorData; }
    public DEException setErrorData(Object errorData) { this.errorData = errorData; return this; }
}
