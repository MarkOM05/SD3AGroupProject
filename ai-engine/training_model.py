# Trains the valuation model on the cleaned data and saves the best one.
# Run data.py first, then:  python training_model.py
# Saves the model and results in a folder called models

import os
import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import HistGradientBoostingRegressor, RandomForestRegressor
from sklearn.linear_model import LinearRegression
from sklearn.metrics import mean_absolute_error, mean_squared_error, r2_score
from sklearn.model_selection import GridSearchCV

# the random forest was the sprint 1 model its too big for github 194mb so its off for now
# set this to True to train it again and compare it with the others
TRAIN_RANDOM_FOREST = False

# 1. load the train and test data made by the cleaning script
train = pd.read_csv("data/processed/train.csv")
test = pd.read_csv("data/processed/test.csv")

# X = the house details (inputs), y = the price (what we want to predict)
X_train = train.drop(columns="price")
y_train = train["price"]
X_test = test.drop(columns="price")
y_test = test["price"]


# works out the three scores for a model on the test data
def evaluate(model):
    predictions = model.predict(X_test)
    mae = mean_absolute_error(y_test, predictions)            # average error in euros
    rmse = np.sqrt(mean_squared_error(y_test, predictions))   # like MAE big misses count more
    r2 = r2_score(y_test, predictions)                        # 1.0 = perfect
    return mae, rmse, r2


# random forest tuned with GridSearchCV
# It tries every combination of these settings 2 * 3 = 6 scoring each one with 5 fold cross validation on the training data and keeps the best
def train_random_forest():
    settings = {
        "n_estimators": [100, 300],     # how many trees
        "max_depth": [10, 20, None],    # how deep each tree can go None = no limit
    }
    search = GridSearchCV(RandomForestRegressor(random_state=27), settings, cv=5, n_jobs=-1) # for anyone running my code if it takes too long to run change cv which means cross validation to a lower number and itll run faster but be less accurate its an exponential increase in time complexity so itll save you a good bit of time jobs -1 also optimizes it to use all your cpu cores
    search.fit(X_train, y_train)
    print("Random forest trained Best settings:", search.best_params_)
    return search.best_estimator_, search.best_params_


# gradient boosting tuned with GridSearchCV the same way
# each new tree fixes the mistakes of the ones before it so it needs fewer smaller trees than the forest
# which makes it more accurate here and a tiny file
def train_gradient_boosting():
    settings = {
        "max_iter": [200, 500],          # how many trees
        "learning_rate": [0.05, 0.1],    # how much each tree corrects the last ones
        "max_leaf_nodes": [31, 63],      # how detailed each tree can be
    }
    search = GridSearchCV(HistGradientBoostingRegressor(random_state=27), settings, cv=5, n_jobs=-1)
    search.fit(X_train, y_train)
    print("Gradient boosting trained Best settings:", search.best_params_)
    return search.best_estimator_, search.best_params_


# linear regression
baseline = LinearRegression()
baseline.fit(X_train, y_train)
print("Linear regression trained")

boosting, boosting_settings = train_gradient_boosting()

models = {"Linear regression": baseline, "Gradient boosting": boosting}
best_settings = {"Gradient boosting": boosting_settings}
if TRAIN_RANDOM_FOREST:
    models["Random forest"], best_settings["Random forest"] = train_random_forest()

# evaluate them all on the test data, which none of the models have seen
results = pd.DataFrame(
    [evaluate(model) for model in models.values()],
    index=list(models),
    columns=["MAE €", "RMSE €", "R2"],
).round({"MAE €": 0, "RMSE €": 0, "R2": 3})
print("\nResults on the test data:")
print(results)

# save whichever model has the lowest average error
# compress makes the file smaller so it fits on github
os.makedirs("models", exist_ok=True)
best_name = results["MAE €"].idxmin()
joblib.dump(models[best_name], "models/valuation_model.joblib", compress=3)
size = os.path.getsize("models/valuation_model.joblib") / 1_000_000
print(f"\nSaved {best_name} to models/valuation_model.joblib ({size:.1f} MB)")

# save the results to a text file for the report
with open("models/results.txt", "w", encoding="utf-8") as f:
    f.write(f"Train rows: {len(train)}, Test rows: {len(test)}\n\n")
    f.write(results.to_string())
    for name, settings in best_settings.items():
        f.write(f"\n\n{name} best settings: {settings}")
    f.write(f"\nSaved model: {best_name} ({size:.1f} MB)\n")