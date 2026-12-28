// STUB of upstream apps/opik-backend/src/main/java/com/comet/opik/infrastructure/log/tables/UserLogTableFactory.java
// (comet-ml/opik@25d8c05d): the interface and its nested DAO interface verbatim; the static factory method and the
// package-private UserLogTableFactoryImpl (R2DBC DAOs for ClickHouse) are left out. ClickHouseAppender only calls
// getDAO(..).saveAll(..), which the tests implement with a fake.
package com.comet.opik.infrastructure.log.tables;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.comet.opik.domain.evaluators.UserLog;
import reactor.core.publisher.Mono;

import java.util.List;

public interface UserLogTableFactory {

    interface UserLogTableDAO {
        Mono<Void> saveAll(List<ILoggingEvent> events);
    }

    UserLogTableDAO getDAO(UserLog userLog);

}
