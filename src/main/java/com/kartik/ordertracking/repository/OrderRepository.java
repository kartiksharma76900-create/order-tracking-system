package com.kartik.ordertracking.repository;

import com.kartik.ordertracking.model.Order;
import com.kartik.ordertracking.model.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderRepository extends JpaRepository<Order, Long> {
    List<Order> findByStatus(OrderStatus status);
}
