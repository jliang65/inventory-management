package com.jeff.inventorymanagement.service;

import java.util.List;
import java.util.Objects;

import com.jeff.inventorymanagement.dto.ProductResponse;
import com.jeff.inventorymanagement.dto.SupplierDto;
import com.jeff.inventorymanagement.entity.Product;
import com.jeff.inventorymanagement.entity.Supplier;
import com.jeff.inventorymanagement.repository.ProductRepository;
import com.jeff.inventorymanagement.repository.SupplierRepository;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Service
public class SupplierService {
    private static final String PRODUCTS_BY_ID_CACHE = "productsById";

    private final SupplierRepository supplierRepository;
    private final ProductRepository productRepository;
    private final CacheManager cacheManager;

    public SupplierService(SupplierRepository supplierRepository,
                           ProductRepository productRepository,
                           CacheManager cacheManager) {
        this.supplierRepository = supplierRepository;
        this.productRepository = productRepository;
        this.cacheManager = cacheManager;
    }

    public List<Supplier> findAll() {
        return supplierRepository.findAll();
    }

    public List<SupplierDto> findAllAsDto() {
        return findAll().stream()
            .map(this::toDto)
            .toList();
    }

    public Supplier findById(Long id) {
        return supplierRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supplier not found"));
    }
    
    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public Supplier save(Supplier supplier) {
        return supplierRepository.save(supplier);
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public Supplier update(Long id, Supplier updatedSupplier) {
        Supplier target = findById(id);
        target.setName(updatedSupplier.getName());
        target.setContactName(updatedSupplier.getContactName());
        target.setEmail(updatedSupplier.getEmail());
        target.setPhone(updatedSupplier.getPhone());
        target.setAddress(updatedSupplier.getAddress());
        target.setActive(updatedSupplier.getActive());
        return supplierRepository.save(target);
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public void deleteById(Long id) {
        if (!supplierRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Supplier not found");
        }
        supplierRepository.deleteById(id);
    }

    public SupplierDto toDto(Supplier supplier) {
        SupplierDto dto = new SupplierDto();
        dto.setId(supplier.getId());
        dto.setName(supplier.getName());
        dto.setContactName(supplier.getContactName());
        dto.setEmail(supplier.getEmail());
        dto.setPhone(supplier.getPhone());
        dto.setAddress(supplier.getAddress());
        dto.setActive(supplier.getActive());
        return dto;
    }

    public Supplier toEntity(SupplierDto dto) {
        Supplier supplier = new Supplier();
        supplier.setName(dto.getName());
        supplier.setContactName(dto.getContactName());
        supplier.setEmail(dto.getEmail());
        supplier.setPhone(dto.getPhone());
        supplier.setAddress(dto.getAddress());
        supplier.setActive(dto.getActive() != null ? dto.getActive() : true);
        return supplier;
    }

    public SupplierDto findByIdAsDto(Long id) {
        return toDto(findById(id));
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public SupplierDto saveFromDto(SupplierDto dto) {
        Supplier supplier = toEntity(dto);
        return toDto(save(supplier));
    }

    @Transactional
    public SupplierDto updateFromDto(Long id, SupplierDto dto) {
        Supplier target = findById(id);
        boolean supplierNameChanged = !Objects.equals(target.getName(), dto.getName());
        target.setName(dto.getName());
        target.setContactName(dto.getContactName());
        target.setEmail(dto.getEmail());
        target.setPhone(dto.getPhone());
        target.setAddress(dto.getAddress());
        target.setActive(dto.getActive());
        Supplier saved = supplierRepository.save(target);
        if (supplierNameChanged) {
            updateCachedSupplierName(saved);
        }
        return toDto(saved);
    }

    private void updateCachedSupplierName(Supplier supplier) {
        Cache cache = cacheManager.getCache(PRODUCTS_BY_ID_CACHE);
        if (cache == null) {
            return;
        }

        for (Product product : productRepository.findBySupplierId(supplier.getId())) {
            ProductResponse cached = cache.get(product.getId(), ProductResponse.class);
            if (cached == null) {
                continue;
            }
            cached.setSupplierName(supplier.getName());
            cache.put(product.getId(), cached);
        }
    }
}