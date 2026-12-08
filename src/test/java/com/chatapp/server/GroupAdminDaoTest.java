package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroupAdminDaoTest {
    @Test
    void selectsOnlySupportedSortColumnsAndDirections() throws Exception {
        assertEquals("g.conversation_id", GroupAdminDao.orderBy("NAME", ""));
        assertEquals("g.created_at ASC, g.conversation_id", GroupAdminDao.orderBy("CREATED", "ASC"));
        assertEquals("lower(g.group_name) DESC, g.conversation_id", GroupAdminDao.orderBy("NAME", "DESC"));
        assertEquals("VALIDATION", assertThrows(Protocol.Failure.class,
            () -> GroupAdminDao.orderBy("STATUS", "ASC")).code());
        assertEquals("VALIDATION", assertThrows(Protocol.Failure.class,
            () -> GroupAdminDao.orderBy("NAME", "REVERSE")).code());
    }
}
