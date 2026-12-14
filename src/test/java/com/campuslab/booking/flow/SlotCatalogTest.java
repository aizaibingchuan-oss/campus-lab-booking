package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.mapper.DeviceMapper;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.web.ApiProblem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SlotCatalogTest {
    @Mock private BookingMapper store;
    @Mock private DeviceMapper devices;
    @Mock private ApplicationEventPublisher events;

    @Test
    void getFallsBackToDbForCrossInstanceCreatedSlotThenCachesLocally() {
        SlotCatalog catalog = new SlotCatalog(store, devices, events);
        LabSlot remoteCreated = new LabSlot(88L, 1L, Mode.HOT, 1000L, 2000L, 9000L, 20, 30000L);
        when(store.findSlot(88L)).thenReturn(remoteCreated);

        LabSlot first = catalog.get(88L);
        LabSlot second = catalog.get(88L);

        assertEquals(remoteCreated, first);
        assertEquals(remoteCreated, second);
        verify(store, times(1)).findSlot(88L);
    }

    @Test
    void getThrows404WhenNotFoundAnywhere() {
        SlotCatalog catalog = new SlotCatalog(store, devices, events);
        when(store.findSlot(404L)).thenReturn(null);

        ApiProblem error = assertThrows(ApiProblem.class, () -> catalog.get(404L));
        assertEquals("SLOT_NOT_FOUND", error.getMessage());
    }
}
