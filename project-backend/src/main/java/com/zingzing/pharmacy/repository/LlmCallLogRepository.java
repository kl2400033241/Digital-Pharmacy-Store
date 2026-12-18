package com.zingzing.pharmacy.repository;

import com.zingzing.pharmacy.model.LlmCallLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface LlmCallLogRepository extends JpaRepository<LlmCallLog, String>, JpaSpecificationExecutor<LlmCallLog> {

    /** Aggregate token usage over every persisted call. */
    interface TokenAggregate {
        long getCalls();
        long getCallsWithUsage();
        long getInputTokens();
        long getOutputTokens();
        long getTotalTokens();
    }

    @Query("""
            select count(l) as calls,
                   coalesce(sum(case when l.totalTokens > 0 then 1 else 0 end), 0) as callsWithUsage,
                   coalesce(sum(l.inputTokens), 0) as inputTokens,
                   coalesce(sum(l.outputTokens), 0) as outputTokens,
                   coalesce(sum(l.totalTokens), 0) as totalTokens
            from LlmCallLog l""")
    TokenAggregate tokenAggregate();
}
