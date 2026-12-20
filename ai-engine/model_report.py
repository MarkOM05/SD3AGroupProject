# charts and numbers that show the valuation model isnt overfitting or underfitting
# run it from the AL_Group_project folder because thats where the data and model are
#   cd C:\Users\zacri\PycharmProjects\AL_Group_project
#   python ..\sd3agroupproject\ai-engine\model_report.py
# the charts get saved in models/plots and pop up at the end

import os

import joblib
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
from matplotlib.ticker import FuncFormatter
from sklearn.metrics import mean_absolute_error, r2_score
from sklearn.model_selection import learning_curve

BLUE = "#257de0"
ORANGE = "#f47230"
GREY = "#9c9c9c"

os.makedirs("models/plots", exist_ok=True)


# turns 400000 into €400k and 1200000 into €1.2M so the charts are easy to read
def euro(value, _=None):
    if value >= 1_000_000:
        return f"€{value / 1_000_000:.1f}M"
    return f"€{value / 1000:.0f}k"


# the same data the model was trained and tested on
train = pd.read_csv("data/processed/train.csv")
test = pd.read_csv("data/processed/test.csv")
X_train, y_train = train.drop(columns="price"), train["price"]
X_test, y_test = test.drop(columns="price"), test["price"]

model = joblib.load("models/valuation_model.joblib")


# 1 the numbers
# if the training score is way better than the test score the model is overfitting
# if both are bad the model is underfitting
train_predictions = model.predict(X_train)
test_predictions = model.predict(X_test)

train_mae = mean_absolute_error(y_train, train_predictions)
test_mae = mean_absolute_error(y_test, test_predictions)
guess_mae = mean_absolute_error(y_test, [y_train.mean()] * len(y_test))  # just guessing the average price

print("average error on training houses:", euro(train_mae))
print("average error on test houses:    ", euro(test_mae))
print("just guessing the average price: ", euro(guess_mae))
print("R2 on training houses:", round(r2_score(y_train, train_predictions), 2))
print("R2 on test houses:    ", round(r2_score(y_test, test_predictions), 2))


# 2 bar chart how far off the guesses are shorter bar is better
plt.figure(figsize=(8, 5))
bars = plt.bar(["Houses it trained on", "New houses\n(never seen)", "Just guessing\nthe average price"],
               [train_mae, test_mae, guess_mae], color=[BLUE, ORANGE, GREY])
plt.bar_label(bars, labels=[euro(train_mae), euro(test_mae), euro(guess_mae)], fontsize=12)
plt.title("How far off is the price guess on average? (shorter is better)")
plt.ylabel("Average error")
plt.gca().yaxis.set_major_formatter(FuncFormatter(euro))
plt.tight_layout()
plt.savefig("models/plots/train_vs_test.png", dpi=150)


# 3 learning curve the main overfitting check
# trains the model on more and more houses and checks the error on houses it learned from and on houses it didnt
# if the two lines get closer and level off the model is learning properly
print("working out the learning curve this takes a minute...")
sizes, train_scores, test_scores = learning_curve(model, X_train, y_train, cv=5, n_jobs=-1,
                                                  train_sizes=np.linspace(0.1, 1.0, 6),
                                                  scoring="neg_mean_absolute_error")

plt.figure(figsize=(8, 5))
plt.plot(sizes, -train_scores.mean(axis=1), "o-", color=BLUE, label="Houses it trained on")
plt.plot(sizes, -test_scores.mean(axis=1), "o-", color=ORANGE, label="New houses (never seen)")
plt.title("More training houses = the two lines get closer (not overfitting)")
plt.xlabel("Number of houses used for training")
plt.ylabel("Average error")
plt.gca().yaxis.set_major_formatter(FuncFormatter(euro))
plt.ylim(bottom=0)
plt.legend()
plt.grid(alpha=0.3)
plt.tight_layout()
plt.savefig("models/plots/learning_curve.png", dpi=150)


# 4 predicted vs actual price for the new houses
# the closer the dots are to the dashed line the better the guesses
plt.figure(figsize=(7, 7))
top = max(y_test.max(), test_predictions.max())
plt.scatter(y_test, test_predictions, s=10, alpha=0.4, color=BLUE)
plt.plot([0, top], [0, top], "--", color=GREY, label="Perfect guess")
plt.text(top * 0.05, top * 0.9, "guessed too high", color=GREY, fontsize=11)
plt.text(top * 0.65, top * 0.1, "guessed too low", color=GREY, fontsize=11)
plt.title("Each dot is a house: real price vs what the model guessed")
plt.xlabel("Real price")
plt.ylabel("Model's guess")
plt.gca().xaxis.set_major_formatter(FuncFormatter(euro))
plt.gca().yaxis.set_major_formatter(FuncFormatter(euro))
plt.legend()
plt.grid(alpha=0.3)
plt.tight_layout()
plt.savefig("models/plots/predicted_vs_actual.png", dpi=150)

print("charts saved in models/plots")

# shows all 3 charts in their own windows close them to finish
plt.show()