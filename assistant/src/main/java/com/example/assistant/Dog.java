package com.example.assistant;

import org.springframework.data.annotation.Id;

// look mom no lombok!
record Dog(@Id int id, String name, String description) {
}
