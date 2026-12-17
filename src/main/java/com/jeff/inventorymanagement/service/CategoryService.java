package com.jeff.inventorymanagement.service;

import java.util.List;
import java.util.Objects;

import com.jeff.inventorymanagement.dto.ProductResponse;
import com.jeff.inventorymanagement.entity.Category;
import com.jeff.inventorymanagement.entity.Product;
import com.jeff.inventorymanagement.repository.CategoryRepository;
import com.jeff.inventorymanagement.repository.ProductRepository;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import com.jeff.inventorymanagement.dto.CategoryDto;


@Service
public class CategoryService {
    private static final String PRODUCTS_BY_ID_CACHE = "productsById";

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final CacheManager cacheManager;

    public CategoryService(CategoryRepository categoryRepository,
                           ProductRepository productRepository,
                           CacheManager cacheManager) {
        this.categoryRepository = categoryRepository;
        this.productRepository = productRepository;
        this.cacheManager = cacheManager;
    }
    
    // Add methods like findAll(), findById(), save(), deleteById()

    public List<Category> findAll() {
        return categoryRepository.findAll();
    }

    public Category findById(Long id) {
        return categoryRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Category not found"));
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public Category save(Category category) {
        if (categoryRepository.existsByName(category.getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Category name already exists");
        }
        return categoryRepository.save(category);
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public Category update(Long id, Category updatedCategory) {
        Category target = findById(id);
        
        // Check if name is not already taken
        if (!target.getName().equals(updatedCategory.getName()) 
                && categoryRepository.existsByName(updatedCategory.getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Category name already exists");
        }
        
        target.setName(updatedCategory.getName());
        return categoryRepository.save(target);
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public void delete(Long id) {
        Category category = findById(id);
        categoryRepository.delete(category);
    }

    public CategoryDto toDto(Category category) {
        CategoryDto dto = new CategoryDto();
        dto.setId(category.getId());
        dto.setName(category.getName());
        return dto;
    }

    public Category toEntity(CategoryDto dto) {
        Category category = new Category();
        category.setName(dto.getName());
        return category;
    }

    public CategoryDto findByIdAsDto(Long id) {
        return toDto(findById(id));
    }

    @Transactional
    @CacheEvict(cacheNames = "productsById", allEntries = true)
    public CategoryDto saveFromDto(CategoryDto dto) {
        Category category = toEntity(dto);
        return toDto(save(category));
    }

    public List<CategoryDto> findAllAsDto() {
        return findAll().stream()
            .map(this::toDto)
            .toList();
    }

    @Transactional
    public CategoryDto updateFromDto(Long id, CategoryDto dto) {
        Category target = findById(id);
        boolean categoryNameChanged = !Objects.equals(target.getName(), dto.getName());

        if (categoryNameChanged && categoryRepository.existsByName(dto.getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Category name already exists");
        }

        target.setName(dto.getName());
        Category saved = categoryRepository.save(target);
        if (categoryNameChanged) {
            updateCachedCategoryName(saved);
        }
        return toDto(saved);
    }

    private void updateCachedCategoryName(Category category) {
        Cache cache = cacheManager.getCache(PRODUCTS_BY_ID_CACHE);
        if (cache == null) {
            return;
        }

        for (Product product : productRepository.findByCategoryId(category.getId())) {
            ProductResponse cached = cache.get(product.getId(), ProductResponse.class);
            if (cached == null) {
                continue;
            }
            cached.setCategoryName(category.getName());
            cache.put(product.getId(), cached);
        }
    }
}
