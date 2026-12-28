// STUB (bug hunt): the real exception (common/message) creates a Jackson ObjectMapper in a static initializer and
// depends on common/data StringUtils. TbMsgPackProcessingContext only stores the exception in exceptionsMap.
package org.thingsboard.server.common.msg.queue;

public class RuleEngineException extends Exception {
    public RuleEngineException(String message) {
        super(message != null ? message : "Unknown");
    }
}
